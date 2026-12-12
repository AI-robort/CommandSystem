package org.blackhuhu.commandsystem.subsystem.database.lua_code_library;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.lua.LuaKernel;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.file_web.*;
import org.blackhuhu.commandsystem.api.database.file_web.detail_file.LuaFileDetail;
import org.blackhuhu.commandsystem.api.database.lua_code_library.*;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.backend.lua.LuaExecutorImpl;
import org.blackhuhu.commandsystem.subsystem.backend.lua.LuaImage;
import org.blackhuhu.commandsystem.util.Side;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

/** 一份账号存储。执行片段持读锁并行，发布、快照、建帧与注销在写锁内完成。 */
@Version("1.0.0")
@RegisterDatabase(key = LuaCodeLibrary.KEY, side = Side.COMMON)
public final class LuaCodeLibraryImpl implements LuaCodeLibrary, AutoCloseable {
    final ReentrantReadWriteLock gate = new ReentrantReadWriteLock(true);
    private final Map<String, LuaCodePageImpl> pages = new LinkedHashMap<>();
    private final Map<UUID, LuaRefImpl> live = new LinkedHashMap<>();
    private final Map<String, LuaRefImpl> addresses = new HashMap<>();
    private final Map<UUID, LuaRef.Snapshot> dormant = new LinkedHashMap<>();
    private final Map<UUID, LuaRef.Invocation> pending = new LinkedHashMap<>();
    private final Map<UUID, LuaCommandLog> commandLogs = new HashMap<>();
    private final Set<UUID> restart = new LinkedHashSet<>();
    private final Map<UUID, Set<UUID>> restartByRef = new HashMap<>();
    private boolean restored;
    private boolean closed;
    private Build building;
    private volatile LuaKernel kernel;
    private DatabaseRegistry database;
    private FileWeb files;
    DataObjectCodec objects;
    Runnable changed;

    public void bind(LuaKernel kernel, DatabaseRegistry database, FileWeb files, DataObjectCodec objects, Runnable markDirty) {
        boundary(() -> {
            if (this.kernel != null && this.kernel != kernel) throw new IllegalStateException("Lua 库不能更换运行时");
            if (this.kernel == null) {
                this.database = Objects.requireNonNull(database);
                this.files = Objects.requireNonNull(files);
                this.objects = Objects.requireNonNull(objects);
                this.changed = Objects.requireNonNull(markDirty);
                this.kernel = Objects.requireNonNull(kernel);
            }
            return null;
        });
    }

    public LuaKernel kernel() { return Objects.requireNonNull(kernel, "Lua 库尚未装配"); }
    public DatabaseRegistry database() { return database; }
    public boolean busy() { return read(() -> !pages.isEmpty() || !live.isEmpty() || !dormant.isEmpty() || !pending.isEmpty()); }

    <T> T read(Supplier<T> op) {
        gate.readLock().lock();
        try { return op.get(); } finally { gate.readLock().unlock(); }
    }

    void lock() {
        if (gate.getReadHoldCount() != 0 && !gate.isWriteLockedByCurrentThread()) {
            throw new IllegalStateException("请在当前 Lua 片段退出后再执行库操作");
        }
        gate.writeLock().lock();
    }

    void checkOpen() {
        if (closed) throw new IllegalStateException("Lua 库已关闭");
    }

    public <T> T boundary(Supplier<T> op) {
        lock();
        try { checkOpen(); return op.get(); } finally { gate.writeLock().unlock(); }
    }

    @Override public Optional<LuaCodePage> getPage(String path) {
        return read(() -> {
            checkOpen();
            LuaCodePageImpl known = pages.get(path);
            return known != null ? Optional.of(known) : files.getNode(path).map(n -> pages.get(n.path()));
        });
    }

    @Override public LuaCodePage load(String path) throws IOException {
        lock();
        try {
            checkOpen();
            LuaCodePageImpl page = retain(path);
            page.holds++;
            collect();
            return page;
        } finally { gate.writeLock().unlock(); }
    }

    private LuaCodePageImpl retain(String path) throws IOException {
        // HTML 的工厂声明 ParsedFile，实际快照同时提供 LuaFileDetail。由 branch 核实读取口。
        WebNode<?> raw = files.retainRoot(path);
        try {
            ImportWebNode<LuaFileDetail> node = branch(raw);
            LuaCodePageImpl page = pages.get(node.path());
            if (page == null) page = new LuaCodePageImpl(this, node);
            if (page.current == null || page.needsUpdate() || node != page.node) {
                try { build(page, node); }
                catch (RuntimeException e) {
                    if (page.current == null || node != page.node) throw e;
                    page.error = e;
                }
            }
            return page;
        } catch (RuntimeException | Error e) {
            files.releaseRoot(raw);
            throw e;
        }
    }

    @SuppressWarnings("unchecked")
    private static ImportWebNode<LuaFileDetail> branch(WebNode<?> node) {
        if (!(node instanceof ImportWebNode<?> branch) || !(node.read().data() instanceof LuaFileDetail)) {
            throw new IllegalArgumentException("不是 Lua 文件节点 " + node.path());
        }
        return (ImportWebNode<LuaFileDetail>) branch;
    }

    @Override public boolean releasePage(LuaCodePage page) {
        return boundary(() -> {
            if (!(page instanceof LuaCodePageImpl p) || pages.get(p.path) != p || p.holds == 0) return false;
            p.holds--;
            release(p);
            return true;
        });
    }

    private void release(LuaCodePageImpl page) {
        files.releaseRoot(page.node);
        collect();
    }

    private void collect() {
        var keep = new HashSet<LuaCodePageImpl>();
        var queue = new ArrayDeque<LuaCodePageImpl>();
        for (var page : pages.values()) if (page.holds + page.refs != 0) queue.add(page);
        while (!queue.isEmpty()) {
            var page = queue.remove();
            if (keep.add(page)) for (var child : page.current.imports().values()) queue.add(child.page());
        }
        pages.values().removeIf(page -> {
            if (keep.contains(page)) return false;
            page.current = null;
            return true;
        });
    }

    UpdateResult refresh(LuaCodePageImpl page) {
        return boundary(() -> {
            if (pages.get(page.path) != page) throw new IllegalStateException("代码页已被回收");
            LuaImage old = page.current;
            if (!page.needsUpdate() && page.node.updateError().isEmpty()) {
                return page.error == null ? UpdateResult.UNCHANGED : UpdateResult.FAILED;
            }
            try {
                build(page, page.node);
                collect();
                return old == page.current ? UpdateResult.UNCHANGED : UpdateResult.UPDATED;
            } catch (RuntimeException e) {
                page.error = e;
                return UpdateResult.FAILED;
            }
        });
    }

    private void build(LuaCodePageImpl root, ImportWebNode<LuaFileDetail> source) {
        if (building != null) throw new IllegalStateException("不能递归构建 Lua 代码库");
        var batch = building = new Build();
        try {
            batch.known.put(root.path, root);
            batch.prepare(source);
            // 子页也可以作为入口单独刷新。沿旧图找出所有仍使用旧子页的父页。
            boolean added;
            do {
                added = false;
                for (var page : pages.values()) {
                    if (batch.selected.containsKey(page)) continue;
                    if (page.current.imports().values().stream().anyMatch(old ->
                            batch.selected.getOrDefault(old.page(), old) != old)) {
                        batch.prepare(page.node);
                        added = true;
                    }
                }
            } while (added);
            batch.selected.forEach((page, image) -> {
                page.current = image;
                page.node = batch.sources.get(page);
                page.error = null;
                page.failedBatch = null;
                pages.put(page.path, page);
            });
        } catch (RuntimeException failure) {
            batch.touched.forEach(p -> {
                p.error = failure;
                // 只缓存已读出源码后的编译或初始化错误。临时读取错误仍可重试。
                p.failedBatch = batch.compiling == null ? null : batch.changes;
            });
            throw failure;
        } finally { building = null; }
    }

    private final class Build {
        final DirtyMarkTransfer changes = new DirtyMarkTransfer();
        final Map<String, LuaCodePageImpl> known = new HashMap<>(pages);
        final Map<LuaCodePageImpl, ImportWebNode<LuaFileDetail>> sources = new IdentityHashMap<>();
        final Set<LuaCodePageImpl> touched = new LinkedHashSet<>();
        final Map<LuaCodePageImpl, LuaImage> selected = new LinkedHashMap<>();
        ImportWebNode.Snapshot<LuaFileDetail> source;
        LuaCodePageImpl compiling;
        Map<String, LuaImage> dependencies;

        LuaImage prepare(ImportWebNode<LuaFileDetail> node) {
            var page = known.computeIfAbsent(node.path(), k -> new LuaCodePageImpl(LuaCodeLibraryImpl.this, node));
            LuaImage done = selected.get(page);
            if (done != null) return done;
            if (!touched.add(page)) throw new IllegalArgumentException("循环 import " + node.path());
            if (touched.size() - selected.size() > 128) throw new IllegalArgumentException("Lua 导入层级超限 " + node.path());
            sources.put(page, node);
            node.read(changes);
            page.dirty.markClean();
            var snapshot = node.read(page.dirty);
            node.updateError().ifPresent(e -> { throw new IllegalStateException("文件重载失败 " + node.path(), e); });
            var imports = new LinkedHashMap<String, LuaImage>();
            var versions = new LinkedHashMap<String, LuaInstance.Version>();
            snapshot.data().imports().forEach((relative, alias) -> {
                var child = prepare(branch(snapshot.children().get(relative)));
                if (imports.put(alias, child) != null) throw new IllegalArgumentException("重复导入别名 " + alias);
                versions.put(alias, child.version());
            });
            if (page.current != null && page.current.sameSource(snapshot)
                    && page.current.imports().equals(imports)) {
                selected.put(page, page.current);
            } else {
                compiling = page;
                source = snapshot;
                dependencies = Collections.unmodifiableMap(imports);
                var result = kernel().compile(page, snapshot, Collections.unmodifiableMap(versions));
                if (selected.get(page) == null || result != selected.get(page).version()) {
                    throw new IllegalStateException("Lua 核心未生成对应的候选版本 " + page.path);
                }
                compiling = null;
            }
            return selected.get(page);
        }
    }

    /** 后端只能为正在构建的页绑定这批已选定的依赖，候选资源不进入模板的历史列表。 */
    public LuaImage prepare(LuaCodePageImpl page, ImportWebNode.Snapshot<LuaFileDetail> source,
                            Map<String, LuaInstance.Version> imports,
                            java.util.function.BiFunction<LuaImage, Map<String, LuaImage>, LuaImage> compiler) {
        if (!gate.isWriteLockedByCurrentThread() || building == null || building.compiling != page
                || building.source != source || imports.size() != building.dependencies.size()) {
            throw new IllegalStateException("当前不在该页的编译边界");
        }
        building.dependencies.forEach((name, image) -> {
            if (imports.get(name) != image.version()) throw new IllegalArgumentException("依赖版本不匹配 " + name);
        });
        var next = compiler.apply(page.current, building.dependencies);
        LuaNode.validate(objects, next.defaults(), page.path);
        building.selected.put(page, next);
        return next;
    }

    @Override public LuaRef instantiate(String path) throws IOException { return create(path, null, null, null); }
    LuaRef instantiate(LuaCodePageImpl page) throws IOException { return create(page.path, page, null, null); }

    /** 界面层持有的临时 Ref。构造层时上下文尚未开放，实际发出指令时由原上下文验活。 */
    public LuaRef instantiateGui(String path, RenderContext context) throws IOException {
        if (kernel().side() != Side.CLIENT) throw new IllegalStateException("只能在客户端创建界面 Ref");
        return create(path, null, null, Objects.requireNonNull(context, "context"));
    }

    private LuaRefImpl create(String path, LuaCodePageImpl expected, LuaRef.Snapshot snapshot,
                              RenderContext context) throws IOException {
        lock();
        try {
            checkOpen();
            if (expected != null && pages.get(path) != expected) throw new IllegalStateException("代码页已被回收");
            var page = retain(path);
            page.refs++;
            collect();
            try {
                var ref = new LuaRefImpl(this, page, snapshot, context);
                live.put(ref.refKey(), ref);
                if (!ref.isClosing()) addresses.put(ref.address(), ref);
                dormant.remove(ref.refKey());
                if (snapshot == null) ref.changed.run();
                else validateReplayTargets(ref);
                return ref;
            } catch (RuntimeException | Error e) {
                page.refs--;
                release(page);
                throw e;
            }
        } finally { gate.writeLock().unlock(); }
    }

    @Override public Optional<LuaRef> ref(String address) {
        return read(() -> Optional.<LuaRef>ofNullable(addresses.get(address)));
    }

    @Override public Optional<LuaRef> ref(UUID key) throws IOException {
        lock();
        try {
            checkOpen();
            if (LuaSnapshots.Ref.isClosing(dormant.get(key))) return Optional.empty();
            return Optional.<LuaRef>ofNullable(resolve(key)).filter(r -> !r.isClosing());
        } finally { gate.writeLock().unlock(); }
    }

    private LuaRefImpl resolve(UUID key) throws IOException {
        var saved = dormant.get(key);
        return saved == null ? live.get(key) : create(saved.root().path(), null, saved, null);
    }

    // 第一次恢复值树时即校验全部入口。即使重跑因额度不足暂停，下次存档也不能将旧请求改指新文件。
    private void validateReplayTargets(LuaRefImpl ref) {
        for (UUID id : List.copyOf(restartByRef.getOrDefault(ref.refKey(), Set.of()))) {
            var call = pending.get(id);
            if (!ref.validReplayTarget(call)) {
                LoggerFactory.getLogger(getClass()).warn("Lua 重跑目标的导入路径已变化，跳过调用 {}", id);
                discardReplay(call);
            }
        }
    }

    boolean waitingFor(UUID key) { return restartByRef.containsKey(key); }

    private void consumeReplay(LuaRef.Invocation call) {
        restart.remove(call.callId());
        var ids = restartByRef.get(call.refKey());
        ids.remove(call.callId());
        if (ids.isEmpty()) restartByRef.remove(call.refKey());
    }

    private void discardReplay(LuaRef.Invocation call) {
        consumeReplay(call);
        pending.remove(call.callId());
        changed.run();
        if (waitingFor(call.refKey())) return;
        var ref = live.get(call.refKey());
        if (ref != null && ref.isClosing() && ref.active == 0) remove(ref);
        if (LuaSnapshots.Ref.isClosing(dormant.get(call.refKey()))) dormant.remove(call.refKey());
    }

    void retiring(LuaRefImpl ref) {
        addresses.remove(ref.address());
        if (ref.active == 0 && !waitingFor(ref.refKey())) remove(ref);
        else if (!closed) ref.changed.run();
    }

    void remove(LuaRefImpl ref) {
        if (live.remove(ref.refKey(), ref)) {
            ref.dispose();
            ref.page.refs--;
            release(ref.page);
            if (!closed) ref.changed.run();
        }
    }

    @Override public void destroy(LuaRef ref) {
        if (!(ref instanceof LuaRefImpl r) || r.library != this) throw new IllegalArgumentException("Ref 不属于本库");
        lock();
        try {
            r.retire();
            for (UUID id : List.copyOf(restartByRef.getOrDefault(r.refKey(), Set.of()))) {
                discardReplay(pending.get(id));
            }
        } finally { gate.writeLock().unlock(); }
        kernel().executor().cancelFrames(r);
    }

    // 并行建帧共用库读锁，仅序列化请求登记，避免一次长计算堵住其他 Ref 的提交。
    synchronized void register(LuaRefImpl ref, LuaRef.Invocation call) {
        if (restart.contains(call.callId())) {
            if (pending.get(call.callId()) != call) throw new IllegalArgumentException("重跑请求不匹配");
            consumeReplay(call);
        } else {
            // 有旧请求尚未取得接收名额时，同 Ref 的新调用不能抢在它们前面执行。
            if (waitingFor(call.refKey())) throw new IllegalStateException("Ref 正在等待重跑存档请求");
            if (pending.putIfAbsent(call.callId(), call) != null) throw new IllegalStateException("调用已经提交");
        }
        ref.changed.run();
    }

    synchronized boolean compatible(UUID key, LuaNode old, LuaNode next) {
        for (var call : pending.values()) {
            if (!call.refKey().equals(key)) continue;
            LuaNode original = old.find(call.aliases());
            LuaNode replacement = next.find(call.aliases());
            if (replacement == null || original == null || original.fields != replacement.fields) return false;
        }
        return true;
    }

    synchronized void completed(LuaRefImpl ref, LuaRef.Invocation call) {
        pending.remove(call.callId());
        commandLogs.remove(call.callId());
        if (!closed) ref.changed.run();
        if (--ref.active == 0 && ref.isClosing() && !waitingFor(ref.refKey())) remove(ref);
    }

    /** 每个账号按在途调用分别记账。只为实际提交指令的调用分配记录，宿主调用不能占用登记锁。 */
    public CompletionStage<DataObject> executeCommand(LuaRef.Invocation call, String input,
                                                       Supplier<CompletionStage<DataObject>> dispatch) {
        var log = read(() -> {
            checkOpen();
            synchronized (this) {
                if (pending.get(call.callId()) != call || restart.contains(call.callId())) {
                    throw new IllegalStateException("Lua 指令所属调用已失效");
                }
                return commandLogs.computeIfAbsent(call.callId(), id ->
                        new LuaCommandLog(objects, live.get(call.refKey()).changed, LuaSnapshots.Call.commandsOf(call)));
            }
        });
        return log.execute(input, dispatch);
    }

    @Override public Snapshot snapshot() {
        return boundary(() -> {
            var saved = new LinkedHashMap<>(dormant);
            // 界面 Ref 和等待中的事件只存在于本次界面，读档时没有可恢复的来源上下文。
            live.forEach((id, ref) -> {
                if (ref.renderContext() == null) saved.put(id, ref.snapshot());
            });
            var calls = new ArrayList<LuaRef.Invocation>(pending.size());
            for (var call : pending.values()) {
                if (!saved.containsKey(call.refKey())) continue;
                var log = commandLogs.get(call.callId());
                calls.add(log == null ? call : new LuaSnapshots.Call(call, log.snapshot()));
            }
            return new LuaSnapshots.Library(saved, calls);
        });
    }

    @Override public void restore(Snapshot source) {
        boundary(() -> {
            if (restored || !live.isEmpty() || !pending.isEmpty()) throw new IllegalStateException("Lua 库已经使用或读档");
            var refs = new LinkedHashMap<UUID, LuaRef.Snapshot>();
            source.refs().forEach((id, snapshot) -> {
                if (!Objects.requireNonNull(id).equals(snapshot.refKey())) throw new IllegalArgumentException("Ref 键不一致");
                refs.put(id, new LuaSnapshots.Ref(id, LuaSnapshots.Node.copy(snapshot.root(), 0, new int[1]),
                        LuaSnapshots.Ref.isClosing(snapshot)));
            });
            var calls = new LinkedHashMap<UUID, LuaRef.Invocation>();
            for (var raw : source.pendingCalls()) {
                var call = new LuaSnapshots.Call(raw);
                var saved = refs.get(call.refKey());
                if (saved == null || !saved.root().path().equals(call.rootPath())
                        || calls.putIfAbsent(call.callId(), call) != null) throw new IllegalArgumentException("无效的重跑请求");
                var node = saved.root();
                for (String alias : call.aliases()) {
                    node = node.children().get(alias);
                    if (node == null) throw new IllegalArgumentException("重跑请求引用了不存在的节点 " + alias);
                }
            }
            for (var call : calls.values()) {
                restartByRef.computeIfAbsent(call.refKey(), k -> new LinkedHashSet<>()).add(call.callId());
            }
            refs.entrySet().removeIf(e -> LuaSnapshots.Ref.isClosing(e.getValue()) && !waitingFor(e.getKey()));
            dormant.putAll(refs);
            pending.putAll(calls);
            restart.addAll(calls.keySet());
            restored = true;
            return null;
        });
    }

    @Override public List<LuaRef.Invocation> pendingCalls() {
        return read(() -> { synchronized (this) { return List.copyOf(pending.values()); } });
    }

    @Override public int replayPendingCalls() {
        return boundary(() -> {
            kernel().executor();
            int count = 0;
            for (UUID id : List.copyOf(restart)) {
                var call = pending.get(id);
                if (call == null) continue;
                try {
                    var ref = resolve(call.refKey());
                    if (!restart.contains(id)) continue;
                    ref.replay(call);
                    count++;
                } catch (LuaExecutorImpl.QueueFullException full) {
                    // 容量不足不等于存档入口无效。剩余请求继续保存在 restart 和 pending 中。
                    ((LuaExecutorImpl) kernel().executor()).deferReplay(this);
                    break;
                } catch (IOException | RuntimeException failure) {
                    LoggerFactory.getLogger(getClass()).warn("无法重跑 Lua 调用 {}", id, failure);
                    if (restart.contains(id)) discardReplay(call);
                }
            }
            return count;
        });
    }

    @Override public void close() {
        lock();
        try {
            if (closed) return;
            closed = true;
            restart.forEach(pending::remove);
            restart.clear();
            restartByRef.clear();
            for (var ref : List.copyOf(live.values())) {
                if (ref.isClosing() && ref.active == 0) remove(ref);
                else ref.retire();
                if (ref.active != 0) kernel().executor().cancelFrames(ref);
            }
            for (var page : List.copyOf(pages.values())) {
                while (page.holds > 0) { page.holds--; files.releaseRoot(page.node); }
            }
            collect();
            dormant.clear();
        } finally { gate.writeLock().unlock(); }
    }

    @Override public void init(DataObject data) {}
    @Override public void saveOnRelease() {}
    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
}
