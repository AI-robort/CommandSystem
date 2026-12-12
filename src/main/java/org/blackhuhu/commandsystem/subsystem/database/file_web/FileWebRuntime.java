package org.blackhuhu.commandsystem.subsystem.database.file_web;

import net.minecraft.server.packs.resources.ResourceProvider;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.file_web.WebNode;
import org.blackhuhu.commandsystem.api.database.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

/** 每个运行时一张图。构建时先按路径占位，再逐个解析，最后在同一次提交中发布数据和双向边。 */
public final class FileWebRuntime implements AutoCloseable {
    private static final int MAX_NODES = 4096;
    private static final int MAX_IMPORTS = 256;
    private final FileSources files;
    private final FileWatches watches = new FileWatches();
    private final Function<String, WebNodeFactory<?>> factories;
    private final Map<String, FileNode<?>> nodes = new LinkedHashMap<>();
    private final Map<String, Prepared> prepared = new LinkedHashMap<>();
    private long ticks;
    private boolean closed;

    /** 键只是本次选择下的别名。依赖图仍按真实来源、包根和路径共享。 */
    private static final class Prepared {
        final FileNode<?> node;
        final BooleanSupplier valid;
        final long expires;
        boolean reserved = true;

        Prepared(FileNode<?> node, BooleanSupplier valid, long expires) {
            this.node = node;
            this.valid = valid;
            this.expires = expires;
        }

        boolean available() {
            return node.holds > 0 && valid.getAsBoolean();
        }
    }

    public FileWebRuntime(Path root, Supplier<ResourceProvider> resources,
                          Function<String, WebNodeFactory<?>> factories) {
        this.files = new FileSources(root, resources);
        this.factories = Objects.requireNonNull(factories);
    }

    private void checkOpen() {
        if (closed) throw new IllegalStateException("文件网已关闭");
    }

    synchronized Optional<WebNode<?>> find(String path) {
        checkOpen();
        if (path != null && path.startsWith("pack://")) {
            var item = prepared.get(path);
            return item != null && item.available() ? Optional.of(item.node) : Optional.empty();
        }
        return Optional.ofNullable(nodes.get(files.normalize(path)));
    }

    /** 仅在本地准备请求的工作线程调用。新入口发布前先完整建图，归还旧持有时不占用图锁。 */
    public boolean prepare(String key, String path, Class<?> type, BooleanSupplier valid) throws IOException {
        if (!key.startsWith("pack://")) throw new IllegalArgumentException("无效的控制包文件键");
        FileNode<?> previous = null;
        boolean success;
        synchronized (this) {
            checkOpen();
            if (!valid.getAsBoolean()) return false;
            var node = (FileNode<?>) retain(path, type);
            success = valid.getAsBoolean();
            if (success) {
                var old = prepared.put(key, new Prepared(node, valid, ticks + 200));
                if (old != null && old.reserved) previous = old.node;
            } else previous = node;
        }
        if (previous != null) release(previous);
        return success;
    }

    synchronized byte[] read(String path) throws IOException {
        checkOpen();
        return files.read(files.normalize(path));
    }

    synchronized WebNode<?> retain(String path, Class<?> type) throws IOException {
        checkOpen();
        if (path != null && path.startsWith("pack://")) {
            var item = prepared.get(path);
            if (item == null || !item.available()) throw new IOException("控制包文件未准备或已失效 " + path);
            if (type != null && type != item.node.factory.type()) throw new IllegalArgumentException("文件数据类型不匹配 " + path);
            if (item.reserved) item.reserved = false;
            else item.node.holds++;
            return item.node;
        }
        String id = files.normalize(path);
        FileNode<?> root = nodes.get(id);
        if (root == null) root = newNode(id);
        if (type != null && !type.equals(root.factory.type())) {
            throw new IllegalArgumentException("文件数据类型不匹配 " + id + " / " + type.getName());
        }
        if (root.snapshot == null) {
            try {
                new Load().commit(root);
            } catch (IOException | RuntimeException failure) {
                pruneWatches();
                throw failure;
            }
        }
        root.holds++;
        return root;
    }

    private FileNode<?> newNode(String path) {
        int dot = path.lastIndexOf('.');
        int slash = Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'));
        var factory = dot > slash && dot < path.length() - 1 ? factories.apply(path.substring(dot + 1)) : null;
        if (factory == null) throw new IllegalArgumentException("文件后缀没有登记工厂 " + path);
        return FileNode.create(this, path, factory);
    }

    private final class Load {
        final Map<String, FileNode<?>> pending = new LinkedHashMap<>();
        final ArrayDeque<FileNode<?>> queue = new ArrayDeque<>();
        final List<Runnable> publish = new ArrayList<>();
        final Set<Path> attempted = new HashSet<>();

        private FileNode<?> enqueue(FileNode<?> node) throws IOException {
            if (nodes.size() + pending.size() >= MAX_NODES) throw new IOException("文件网节点数超过 " + MAX_NODES);
            pending.put(node.path(), node);
            queue.add(node);
            return node;
        }

        private FileNode<?> dependency(String id) throws IOException {
            FileNode<?> found = nodes.get(id);
            if (found == null) found = pending.get(id);
            return found == null ? enqueue(newNode(id)) : found;
        }

        boolean commit(FileNode<?> root) throws IOException {
            if (root.snapshot == null) enqueue(root);
            else queue.add(root);
            while (!queue.isEmpty()) {
                var node = queue.remove();
                try {
                    prepare(node);
                } catch (SecurityException outside) {
                    throw outside;
                } catch (IOException | RuntimeException failure) {
                    throw new IOException("加载文件失败 " + node.path() + " / " + failure.getMessage(), failure);
                }
            }
            nodes.putAll(pending);
            publish.forEach(Runnable::run);
            return !publish.isEmpty();
        }

        private <T> void prepare(FileNode<T> node) throws IOException {
            String path = node.path();
            if (node.watched != null && attempted.add(node.watched)) watches.watch(node.watched);
            T data = Objects.requireNonNull(node.factory.parse(path, files.read(path)), "工厂返回空数据");
            node.factory.type().cast(data);
            var links = new LinkedHashMap<String, WebNode<?>>();
            if (node.factory instanceof WebNodeFactory.WithImports<T> factory) {
                for (String relative : factory.imports(data)) {
                    if (links.containsKey(relative)) continue;
                    if (links.size() >= MAX_IMPORTS) throw new IOException("单个文件的依赖数超过 " + MAX_IMPORTS);
                    links.put(relative, dependency(files.resolve(path, relative)));
                }
            }
            if (node.snapshot != null && same(node.snapshot.data(), data)
                    && List.copyOf(node.children.entrySet()).equals(List.copyOf(links.entrySet()))) {
                return;
            }
            publish.add(() -> node.publish(data, Collections.unmodifiableMap(links)));
        }

        private static boolean same(Object left, Object right) {
            return left instanceof DataObject a && right instanceof DataObject b
                    ? DataObjectContents.same(a, b) : Objects.deepEquals(left, right);
        }
    }

    void reload(FileNode<?> node) throws IOException {
        var dirty = new HashSet<DirtyMarkTransfer>();
        Exception failure;
        synchronized (this) {
            checkOpen();
            if (node.snapshot == null) throw new IllegalStateException("节点已回收 " + node.path());
            failure = refresh(List.of(node), dirty);
        }
        dirty.forEach(DirtyMarkTransfer::markDirty);
        if (failure instanceof SecurityException outside) throw outside;
        if (failure instanceof IOException io) throw io;
    }

    /** 每个入口独立提交或回滚。同一批磁盘或资源事件只遍历一次反向边、回收一次。 */
    private Exception refresh(List<FileNode<?>> batch, Set<DirtyMarkTransfer> dirty) {
        var changed = new ArrayDeque<FileNode<?>>();
        Exception error = null;
        for (var node : batch) {
            var load = new Load();
            try {
                if (load.commit(node)) changed.add(node);
                node.error = null;
                node.retryFiles = Set.of();
            } catch (IOException | SecurityException failure) {
                error = failure;
                node.error = failure;
                node.retryFiles = Set.copyOf(load.attempted);
            }
        }
        if (!changed.isEmpty()) {
            var seen = new HashSet<FileNode<?>>();
            while (!changed.isEmpty()) {
                var current = changed.remove();
                if (!seen.add(current)) continue;
                dirty.addAll(current.listeners);
                changed.addAll(current.parents);
            }
            sweep(dirty);
        }
        pruneWatches();
        return error;
    }

    void release(WebNode<?> root) {
        var dirty = new HashSet<DirtyMarkTransfer>();
        synchronized (this) {
            if (!(root instanceof FileNode<?> node) || node.owner != this || node.holds == 0) return;
            if (--node.holds != 0) return;
            prepared.values().removeIf(item -> item.node == node);
            sweep(dirty);
            pruneWatches();
        }
        dirty.forEach(DirtyMarkTransfer::markDirty);
    }

    int collect() {
        int count;
        var dirty = new HashSet<DirtyMarkTransfer>();
        synchronized (this) {
            checkOpen();
            count = sweep(dirty);
            pruneWatches();
        }
        dirty.forEach(DirtyMarkTransfer::markDirty);
        return count;
    }

    /** 从全部持有中的根开始遍历。父节点数量不作为存活条件，断开的环也能整批回收。 */
    private int sweep(Set<DirtyMarkTransfer> dirty) {
        var live = new HashSet<WebNode<?>>();
        var next = new ArrayDeque<FileNode<?>>();
        for (var node : nodes.values()) if (node.holds > 0) next.add(node);
        while (!next.isEmpty()) {
            var current = next.remove();
            if (!live.add(current)) continue;
            for (var child : current.children.values()) next.add((FileNode<?>) child);
        }
        int before = nodes.size();
        nodes.values().removeIf(node -> {
            if (live.contains(node)) return false;
            if (node instanceof FileNode.Branch<?> branch) branch.unlink();
            dirty.addAll(node.listeners);
            node.listeners.clear();
            node.parents.clear();
            node.snapshot = null;
            node.error = null;
            node.retryFiles = Set.of();
            return true;
        });
        return before - nodes.size();
    }

    private void pruneWatches() {
        var paths = new HashSet<Path>();
        for (var node : nodes.values()) {
            if (node.watched != null) paths.add(node.watched);
            paths.addAll(node.retryFiles);
        }
        watches.retain(paths);
    }

    /** 只处理文件系统实际报告过变化的路径。一次保存产生的多个通知合并到同一轮。 */
    public void tick() {
        var dirty = new HashSet<DirtyMarkTransfer>();
        synchronized (this) {
            if (closed) return;
            ticks++;
            boolean collect = false;
            var entries = prepared.values().iterator();
            while (entries.hasNext()) {
                var item = entries.next();
                if (item.available() && (!item.reserved || ticks < item.expires)) continue;
                entries.remove();
                if (item.reserved && --item.node.holds == 0) collect = true;
            }
            if (collect) {
                sweep(dirty);
                pruneWatches();
            }
            var events = watches.poll();
            if (!events.isEmpty()) {
                var batch = nodes.values().stream().filter(node -> affected(node.watched, events)
                        || node.retryFiles.stream().anyMatch(path -> affected(path, events))).toList();
                if (!batch.isEmpty()) refresh(batch, dirty);
            }
        }
        dirty.forEach(DirtyMarkTransfer::markDirty);
    }

    private static boolean affected(Path file, Set<Path> events) {
        for (Path current = file; current != null; current = current.getParent()) {
            if (events.contains(current)) return true;
        }
        return false;
    }

    /** 资源管理器替换完成后，重新读取当前在网的资源。 */
    public void reloadResources() {
        var dirty = new HashSet<DirtyMarkTransfer>();
        synchronized (this) {
            var resources = nodes.values().stream().filter(node -> node.watched == null).toList();
            if (resources.isEmpty()) return;
            refresh(resources, dirty);
        }
        dirty.forEach(DirtyMarkTransfer::markDirty);
    }

    @Override
    public void close() {
        var dirty = new HashSet<DirtyMarkTransfer>();
        synchronized (this) {
            if (closed) return;
            closed = true;
            prepared.clear();
            for (var node : nodes.values()) node.holds = 0;
            sweep(dirty);
            watches.retain(Set.of());
        }
        dirty.forEach(DirtyMarkTransfer::markDirty);
    }
}
