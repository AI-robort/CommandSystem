package org.blackhuhu.commandsystem.util.file_web;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.sub_system.file_web.WebNode;
import org.blackhuhu.commandsystem.api.sub_system.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** 每端一张图。节点按来源提供的身份共享，每个根独立维护上一次成功交付的路径集合。 */
public final class FileWebRuntime implements AutoCloseable {
    /** 入口路径仍然有效，但实际文件已被另一文件替换，原节点不能跨文件继续使用。 */
    public static final class RootReplacedException extends IllegalStateException {
        private RootReplacedException(String key) { super("根文件身份已改变，请归还后重新持有 " + key); }
    }

    /** 由宿主提供当前绑定的读取和监听能力。文件网只持有当前会话，不接触账号和物理目录。 */
    public interface Session {
        boolean valid();
        Object scope();
        /** 本端是否注册了该磁盘来源。引用规则由文件网执行。 */
        boolean diskSource(String key);
        BooleanSupplier bind(String key);
        Graph beginFileGraph(DirtyMarkTransfer dirty, BooleanSupplier bound);
        CompletionStage<FileSource.Snapshot> readFile(String key, DirtyMarkTransfer dirty, BooleanSupplier bound);
        void unwatchFile(String path, DirtyMarkTransfer dirty, BooleanSupplier bound);
    }

    /** 单个文件交付成功不能代替整组图发布。 */
    public interface Graph {
        boolean current();
        boolean published();
    }

    // 资源包也可能提供没有专用解析器的字体、贴图或语言文件。已登记的工厂始终优先。
    private static final WebNodeFactory<byte[]> BYTES = new WebNodeFactory<>() {
        @Override public Class<byte[]> type() { return byte[].class; }
        @Override public byte[] parse(String path, byte[] bytes) { return bytes; }
    };

    private static final int MAX_NODES = 4096;
    private static final int MAX_IMPORTS = 256;
    private static final System.Logger LOGGER = System.getLogger(FileWebRuntime.class.getName());
    private final Function<String, WebNodeFactory<?>> factories;
    private final Map<FileSource.Identity, FileNode<?>> nodes = new IdentityHashMap<>();
    private final Map<DirtyMarkTransfer, Root> roots = new WeakHashMap<>();
    private final Map<FileSource.Identity, Parsing> parsing = new IdentityHashMap<>();
    private boolean closed;

    public FileWebRuntime(Function<String, WebNodeFactory<?>> factories) {
        this.factories = Objects.requireNonNull(factories);
    }

    /** 不强持有脏标记。即使其他根更新了共享节点，也不能提前丢弃本根的旧订阅。 */
    private static final class Root {
        final FileWebView access;
        final String key;
        final BooleanSupplier bound;
        volatile BooleanSupplier packBinding;
        final CompletableFuture<Void> ended = new CompletableFuture<>();
        Map<String, FileNode<?>> paths = Map.of();
        int holds;
        boolean busy;
        boolean releasing;

        Root(FileWebView access, String key) {
            this.access = access;
            this.key = key;
            var entry = access.database.bind(key);
            bound = () -> {
                var pack = packBinding;
                return entry.getAsBoolean() && (pack == null || pack.getAsBoolean());
            };
        }

        FileNode<?> node() { return paths.get(key); }

        boolean live() { return !ended.isDone() && bound.getAsBoolean(); }

        void end(DirtyMarkTransfer dirty) {
            ended.cancel(false);
            for (FileNode<?> file : paths.values()) file.listeners.remove(dirty);
        }
    }

    /** 发布和主动取消只能有一个成功。取消等待不会中断其他根共享的读取或解析。 */
    private static final class Delivery<R> extends CompletableFuture<R> {
        private final AtomicBoolean sealed = new AtomicBoolean();

        @Override public boolean cancel(boolean interrupt) {
            return sealed.compareAndSet(false, true) ? super.cancel(false) : isCancelled();
        }
    }

    private record Body(Object data, List<String> imports) {}
    private record Parsing(Stamp stamp, CompletableFuture<Body> result) {}
    private record Plan(FileSource.Identity identity, String key, WebNodeFactory<?> factory, Stamp stamp,
                        WebNode.Snapshot<?> before, Body body, Map<String, String> links) {}

    private void checkOpen() {
        if (closed) throw new IllegalStateException("文件网已关闭");
    }

    synchronized Optional<WebNode<?>> find(FileWebView access, String path) {
        checkOpen();
        String key = FileKey.normalize(path);
        for (Root root : roots.values()) {
            if (root.access.scope != access.scope || !root.live()) continue;
            FileNode<?> node = root.paths.get(key);
            if (node != null) return Optional.of(node);
        }
        return Optional.empty();
    }

    void checkSubscription(FileNode<?> node, DirtyMarkTransfer dirty) {
        checkOpen();
        Root root = roots.get(dirty);
        if (root == null || !root.live() || !node.listeners.contains(dirty)) {
            throw new SecurityException("该根标记无权访问节点 " + node.path);
        }
    }

    private WebNodeFactory<?> factory(String path) {
        String suffix = FileKey.suffix(path);
        WebNodeFactory<?> factory = suffix.isEmpty() ? null : factories.apply(suffix);
        if (factory == null && (FileKey.resource(path) || FileKey.preview(path))) return BYTES;
        if (factory == null) throw new IllegalArgumentException("文件后缀没有登记工厂 " + path);
        return factory;
    }

    <R> CompletionStage<R> retain(FileWebView access, String path, Class<?> type, DirtyMarkTransfer dirty,
                                  Function<FileNode<?>, R> result) {
        Objects.requireNonNull(dirty);
        String key = FileKey.normalize(path);
        WebNodeFactory<?> factory = factory(key);
        if (type != null && !type.equals(factory.type())) {
            throw new IllegalArgumentException("文件数据类型不匹配 " + key + " / " + type.getName());
        }
        return start(access, key, null, dirty, result);
    }

    <T> CompletionStage<WebNode.Snapshot<T>> read(FileWebView access, WebNode<T> node, DirtyMarkTransfer dirty) {
        Objects.requireNonNull(dirty);
        Objects.requireNonNull(node);
        return start(access, null, node, dirty, current -> node.read(dirty));
    }

    private <R> CompletionStage<R> start(FileWebView access, String key, WebNode<?> held,
                                          DirtyMarkTransfer dirty, Function<FileNode<?>, R> result) {
        Load<R> load;
        synchronized (this) {
            checkOpen();
            access.checkAccess();
            Root root = roots.get(dirty);
            if (root == null) {
                if (held != null) throw new IllegalStateException("未持有文件网入口");
                root = new Root(access, key);
            } else {
                if (!root.live() || root.access.scope != access.scope) throw new SecurityException("根标记绑定已失效");
                if (root.busy) throw new IllegalStateException("同一根标记已有读取在途");
                if (held == null ? !root.key.equals(key) : root.node() != held) {
                    throw new IllegalArgumentException("标记与文件网入口不匹配");
                }
            }
            // 在交还异步任务之前记录代次，避免漏掉线程调度期间到达的变更。
            load = new Load<>(root, dirty, held == null, result);
            roots.put(dirty, root);
            root.busy = true;
        }
        Thread.ofVirtual().name("file-web-read").start(load);
        return load.delivery;
    }

    /** 一轮读取。文件交付和工厂解析都在图锁外进行，最终只在锁内核对并发布。 */
    private final class Load<R> implements Runnable {
        final Root root;
        final DirtyMarkTransfer dirty;
        final boolean retain;
        final Function<FileNode<?>, R> result;
        final Delivery<R> delivery = new Delivery<>();
        final Set<String> attempted = new HashSet<>();
        final Map<String, Plan> paths = new LinkedHashMap<>();
        final Map<FileSource.Identity, Plan> plans = new IdentityHashMap<>();
        final Map<FileSource.Identity, Parsing> owned = new IdentityHashMap<>();
        final Graph graph;
        String currentKey;
        BooleanSupplier packBinding;

        Load(Root root, DirtyMarkTransfer dirty, boolean retain, Function<FileNode<?>, R> result) {
            this.root = root;
            this.dirty = dirty;
            this.retain = retain;
            this.result = result;
            graph = root.access.database.beginFileGraph(dirty, root.bound);
        }

        @Override public void run() {
            R value = null;
            Throwable failure = null;
            Set<String> remove;
            try {
                build();
                synchronized (FileWebRuntime.this) {
                    checkCurrent();
                    remove = new HashSet<>(root.paths.keySet());
                    remove.removeAll(paths.keySet());
                    publish();
                    value = result.apply(root.node());
                }
            } catch (Throwable error) {
                failure = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
                synchronized (FileWebRuntime.this) {
                    remove = new HashSet<>(attempted);
                    if (root.live()) remove.removeAll(root.paths.keySet());
                    if (root.live() && root.node() != null && !(failure instanceof CancellationException)) {
                        root.node().error = failure;
                        FileNode<?> failed = root.paths.get(currentKey);
                        if (failed != null) failed.error = failure;
                    }
                }
            }
            synchronized (FileWebRuntime.this) {
                owned.forEach((identity, work) -> parsing.remove(identity, work));
            }
            detach(root, dirty, remove);
            synchronized (FileWebRuntime.this) {
                root.busy = false;
                if (root.holds == 0 && !root.releasing) roots.remove(dirty, root);
                if (failure == null && !root.live()) failure = new CancellationException("文件网入口已释放");
            }
            if (failure == null) delivery.complete(value);
            else delivery.completeExceptionally(failure);
        }

        void checkCurrent() {
            if (!root.live() || delivery.isCancelled() || !graph.current()
                    || packBinding != null && !packBinding.getAsBoolean()) {
                throw new CancellationException("文件网读取已过期 " + root.key);
            }
        }

        <T> T await(CompletableFuture<T> pending) {
            if (!pending.isDone()) {
                try {
                    CompletableFuture.anyOf(pending, delivery, root.ended).join();
                } catch (CompletionException failure) {
                    // 刷新时，期间收到新通知的旧请求即使异常完成，也应按过期处理。
                    // 首次持有失败可能已经撤销订阅，保留原始的缺文件或解析错误。
                    if (!retain) checkCurrent();
                    throw failure;
                }
            }
            checkCurrent();
            return pending.join();
        }

        void build() throws IOException {
            var queue = new ArrayDeque<String>();
            queue.add(root.key);
            while (!queue.isEmpty()) {
                currentKey = queue.remove();
                if (!attempted.add(currentKey)) continue;
                if (packBinding == null && FileKey.pack(currentKey)) packBinding = root.access.database.bind(currentKey);
                if (attempted.size() > MAX_NODES) throw new IOException("文件网读取超过 " + MAX_NODES + " 个文件");
                checkCurrent();
                WebNodeFactory<?> factory = factory(currentKey);
                var file = await(root.access.database.readFile(currentKey, dirty, root.bound).toCompletableFuture());
                var identity = Objects.requireNonNull(file.identity(), "缺少文件身份");
                Stamp stamp = Objects.requireNonNull(file.stamp(), "缺少文件戳");
                Plan plan = plans.get(identity);
                if (plan == null) {
                    plan = plan(identity, factory, file, stamp);
                    plans.put(identity, plan);
                    queue.addAll(plan.links.values());
                } else if (!plan.stamp.same(stamp) || !plan.factory.type().equals(factory.type())) {
                    throw new IOException("同一文件在本轮中版本或类型不一致 " + currentKey);
                }
                paths.put(currentKey, plan);
            }
        }

        Plan plan(FileSource.Identity id, WebNodeFactory<?> factory, FileSource.Snapshot file, Stamp stamp)
                throws IOException {
            WebNode.Snapshot<?> before;
            Body body;
            Parsing work = null;
            synchronized (FileWebRuntime.this) {
                FileNode<?> node = nodes.get(id);
                before = node == null ? null : node.snapshot;
                if (node != null && !node.needsRebuild(stamp)) {
                    // 跳过解析，不跳过下属依赖的读取与原标记登记。
                    body = new Body(null, List.copyOf(node.children.keySet()));
                } else {
                    body = null;
                    work = parsing.get(id);
                    if (work == null || !work.stamp.same(stamp)) {
                        work = new Parsing(stamp, new CompletableFuture<>());
                        parsing.put(id, work);
                        owned.put(id, work);
                    }
                }
            }
            if (work != null) {
                if (owned.get(id) == work) {
                    try {
                        work.result.complete(parse(factory, file.bytes()));
                    } catch (Throwable error) {
                        work.result.completeExceptionally(error);
                    }
                }
                body = await(work.result);
            }
            var links = new LinkedHashMap<String, String>();
            for (String reference : body.imports) {
                links.putIfAbsent(reference, FileKey.resolve(root.key, currentKey, reference, root.access.database::diskSource));
                if (links.size() > MAX_IMPORTS) throw new IOException("单个文件的依赖数超过 " + MAX_IMPORTS);
            }
            return new Plan(id, currentKey, factory, stamp, before, body, links);
        }

        private <T> Body parse(WebNodeFactory<T> factory, byte[] bytes) throws IOException {
            T data = Objects.requireNonNull(factory.parse(currentKey, bytes), "工厂返回空数据");
            factory.type().cast(data);
            List<String> imports = factory instanceof WebNodeFactory.WithImports<T> branch
                    ? List.copyOf(branch.imports(data)) : List.of();
            return new Body(data, imports);
        }

        void publish() throws IOException {
            var selected = new IdentityHashMap<FileSource.Identity, FileNode<?>>();
            int added = 0;
            for (Plan plan : plans.values()) {
                FileNode<?> node = nodes.get(plan.identity);
                if (node == null) {
                    if (nodes.size() + ++added > MAX_NODES) throw new IOException("文件网节点数超过 " + MAX_NODES);
                    node = FileNode.create(FileWebRuntime.this, plan.identity, plan.key, plan.factory);
                } else if (node.snapshot != plan.before && node.needsRebuild(plan.stamp)) {
                    throw new IOException("其他根已更新此文件 " + plan.key);
                }
                if (!node.factory.type().equals(plan.factory.type())) throw new IOException("文件类型不一致 " + plan.key);
                selected.put(plan.identity, node);
            }
            var next = new LinkedHashMap<String, FileNode<?>>();
            paths.forEach((key, plan) -> next.put(key, selected.get(plan.identity)));
            if (root.node() != null && root.node() != next.get(root.key)) {
                throw new RootReplacedException(root.key);
            }

            var changes = new ArrayList<Runnable>();
            for (Plan plan : plans.values()) {
                FileNode<?> node = selected.get(plan.identity);
                var links = new LinkedHashMap<String, WebNode<?>>();
                plan.links.forEach((relative, key) -> links.put(relative, next.get(key)));
                // 子文件身份被替换时，刷新引用关系，父文件仍保留原文件戳。
                if (node.needsRebuild(plan.stamp) || !node.children.equals(links)) {
                    Object data = plan.body.data != null ? plan.body.data : plan.before.data();
                    changes.add(node.prepare(data, plan.stamp, Collections.unmodifiableMap(links)));
                }
            }
            if (!delivery.sealed.compareAndSet(false, true) || !graph.published()) {
                throw new CancellationException("文件图在发布前已失效");
            }
            // 配置页也可引用当前包。只有成功发布的图才跟随该次选包失效。
            root.packBinding = packBinding;
            nodes.putAll(selected);
            changes.forEach(Runnable::run);
            for (FileNode<?> previous : root.paths.values()) previous.listeners.remove(dirty);
            for (FileNode<?> current : next.values()) {
                current.listeners.add(dirty);
                current.error = null;
            }
            root.paths = next;
            if (retain) root.holds++;
            sweep();
        }
    }

    void release(FileWebView access, WebNode<?> node, DirtyMarkTransfer dirty) {
        Objects.requireNonNull(dirty);
        Objects.requireNonNull(node);
        Root root;
        synchronized (this) {
            root = roots.get(dirty);
            if (root == null || root.access.scope != access.scope || root.node() != node || root.holds == 0) return;
            if (--root.holds != 0) return;
            // 在途请求可能同时结束。旧监听全部撤销之前不可把原标记交给下一次持有。
            root.releasing = true;
            root.end(dirty);
            sweep();
        }
        detach(root, dirty, root.paths.keySet());
        synchronized (this) {
            root.releasing = false;
            if (!root.busy) roots.remove(dirty, root);
        }
    }

    private static void detach(Root root, DirtyMarkTransfer dirty, Set<String> paths) {
        for (String path : paths) {
            if (!root.bound.getAsBoolean()) return;
            try {
                root.access.database.unwatchFile(path, dirty, root.bound);
            } catch (RuntimeException failure) {
                LOGGER.log(System.Logger.Level.WARNING, "解除文件网监听失败 " + path, failure);
            }
        }
    }

    synchronized int collect() {
        checkOpen();
        return sweep();
    }

    /** 切号或断连后，数据库已解除来源监听，此处撤销图上的引用。 */
    public synchronized void removeExpired() {
        roots.entrySet().removeIf(entry -> {
            if (entry.getValue().live()) return false;
            entry.getValue().end(entry.getKey());
            return true;
        });
        sweep();
    }

    private int sweep() {
        Set<FileNode<?>> live = new HashSet<>();
        for (Root root : roots.values()) {
            if (root.live()) live.addAll(root.paths.values());
        }
        // 未刷新的根仍持有之前的路径集合，共享节点也可能已经指向其他根刚发布的新依赖。
        var queue = new ArrayDeque<>(live);
        while (!queue.isEmpty()) {
            for (WebNode<?> child : queue.remove().children.values()) {
                if (live.add((FileNode<?>) child)) queue.add((FileNode<?>) child);
            }
        }
        int before = nodes.size();
        nodes.values().removeIf(node -> {
            if (live.contains(node)) return false;
            if (node instanceof FileNode.Branch<?> branch) branch.unlink();
            node.listeners.clear();
            node.parents.clear();
            node.snapshot = null;
            node.error = null;
            return true;
        });
        return before - nodes.size();
    }

    @Override
    public void close() {
        Map<DirtyMarkTransfer, Root> closing;
        synchronized (this) {
            if (closed) return;
            closed = true;
            closing = new IdentityHashMap<>(roots);
            closing.forEach((dirty, root) -> root.end(dirty));
            roots.clear();
            parsing.clear();
            sweep();
        }
        closing.forEach((dirty, root) -> detach(root, dirty, root.paths.keySet()));
    }
}
