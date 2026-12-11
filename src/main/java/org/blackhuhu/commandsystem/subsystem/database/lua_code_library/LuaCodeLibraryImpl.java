package org.blackhuhu.commandsystem.subsystem.database.lua_code_library;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.lua.LuaKernel;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.file_web.*;
import org.blackhuhu.commandsystem.api.database.file_web.detail_file.LuaFileDetail;
import org.blackhuhu.commandsystem.api.database.lua_code_library.*;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.backend.lua.LuaImage;
import org.blackhuhu.commandsystem.util.Side;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.*;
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
    private final Set<UUID> restart = new LinkedHashSet<>();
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
        WebNode<LuaFileDetail> raw = files.retainRoot(path, LuaFileDetail.class);
        try {
            ImportWebNode<LuaFileDetail> node = branch(raw);
            LuaCodePageImpl page = pages.get(node.path());
            if (page == null) page = new LuaCodePageImpl(this, node);
            if (page.current == null || page.dirty.isDirty() || page.error != null || node != page.node) {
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
            if (!page.dirty.isDirty() && page.error == null && page.node.updateError().isEmpty()) return UpdateResult.UNCHANGED;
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
                pages.put(page.path, page);
            });
        } catch (RuntimeException failure) {
            batch.touched.forEach(p -> { p.dirty.markDirty(); p.error = failure; });
            throw failure;
        } finally { building = null; }
    }

    private final class Build {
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
            if (page.current != null && page.current.version().sourceStamp().same(snapshot.stamp())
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
        building.selected.put(page, next);
        return next;
    }

    @Override public LuaRef instantiate(String path) throws IOException { return create(path, null, null); }
    LuaRef instantiate(LuaCodePageImpl page) throws IOException { return create(page.path, page, null); }

    private LuaRefImpl create(String path, LuaCodePageImpl expected, LuaRef.Snapshot snapshot) throws IOException {
        lock();
        try {
            checkOpen();
            if (expected != null && pages.get(path) != expected) throw new IllegalStateException("代码页已被回收");
            var page = retain(path);
            page.refs++;
            collect();
            try {
                var ref = new LuaRefImpl(this, page, snapshot);
                live.put(ref.refKey(), ref);
                addresses.put(ref.address(), ref);
                dormant.remove(ref.refKey());
                if (snapshot == null) changed.run();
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
            var saved = dormant.get(key);
            if (saved != null) return Optional.of(create(saved.root().path(), null, saved));
            return Optional.<LuaRef>ofNullable(live.get(key)).filter(r -> !r.isClosing());
        } finally { gate.writeLock().unlock(); }
    }

    void retiring(LuaRefImpl ref) {
        addresses.remove(ref.address());
        if (restart.removeIf(id -> {
            if (!pending.get(id).refKey().equals(ref.refKey())) return false;
            pending.remove(id);
            return true;
        })) changed.run();
        if (ref.active == 0) remove(ref);
    }

    void remove(LuaRefImpl ref) {
        if (live.remove(ref.refKey(), ref)) {
            ref.dispose();
            ref.page.refs--;
            release(ref.page);
            if (!closed) changed.run();
        }
    }

    @Override public void destroy(LuaRef ref) {
        if (!(ref instanceof LuaRefImpl r) || r.library != this) throw new IllegalArgumentException("Ref 不属于本库");
        r.close();
        kernel().executor().cancelFrames(r);
    }

    // 并行建帧共用库读锁，仅序列化请求登记，避免一次长计算堵住其他 Ref 的提交。
    synchronized void register(LuaRef.Invocation call) {
        if (restart.contains(call.callId())) {
            if (pending.get(call.callId()) != call) throw new IllegalArgumentException("重跑请求不匹配");
            restart.remove(call.callId());
        } else if (pending.putIfAbsent(call.callId(), call) != null) {
            throw new IllegalStateException("调用已经提交");
        }
        changed.run();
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
        if (!closed) changed.run();
        if (--ref.active == 0 && ref.isClosing()) remove(ref);
    }

    @Override public Snapshot snapshot() {
        return boundary(() -> {
            var saved = new LinkedHashMap<>(dormant);
            live.forEach((id, ref) -> saved.put(id, ref.snapshot()));
            return new LuaSnapshots.Library(saved, List.copyOf(pending.values()));
        });
    }

    @Override public void restore(Snapshot source) {
        boundary(() -> {
            if (restored || !live.isEmpty() || !pending.isEmpty()) throw new IllegalStateException("Lua 库已经使用或读档");
            var refs = new LinkedHashMap<UUID, LuaRef.Snapshot>();
            source.refs().forEach((id, snapshot) -> {
                if (!Objects.requireNonNull(id).equals(snapshot.refKey())) throw new IllegalArgumentException("Ref 键不一致");
                refs.put(id, new LuaSnapshots.Ref(id, LuaSnapshots.Node.copy(snapshot.root(), 0, new int[1])));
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
                try {
                    var ref = (LuaRefImpl) ref(call.refKey()).orElseThrow();
                    ref.replay(call);
                    count++;
                } catch (IOException | RuntimeException failure) {
                    LoggerFactory.getLogger(getClass()).warn("无法重跑 Lua 调用 {}", id, failure);
                    restart.remove(id);
                    pending.remove(id);
                    changed.run();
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
            for (var ref : List.copyOf(live.values())) {
                ref.retire();
                if (ref.active != 0) kernel().executor().cancelFrames(ref);
            }
            for (var page : List.copyOf(pages.values())) {
                while (page.holds > 0) { page.holds--; files.releaseRoot(page.node); }
            }
            collect();
            restart.clear();
            dormant.clear();
        } finally { gate.writeLock().unlock(); }
    }

    @Override public void init(DataObject data) {}
    @Override public void saveOnRelease() {}
    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
}
