package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.file_web.*;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library.*;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_file.LuaFileDetail.Source;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaInstance;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_runtime.LuaRuntime;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_share.LuaMailbox;
import org.blackhuhu.commandsystem.auto_register.lua.LuaRefIndex;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.Prototype;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

import static org.blackhuhu.commandsystem.subsystem.database.FileSystemModule.filesOf;

/** 每个客户端或服务端账号一份运行期库。文件网负责读盘、相对路径、订阅和文件身份。 */
final class LuaFileRuntime implements LuaRuntime, LuaCodeLibrary {
    private final LuaModuleImpl module;
    private final DatabaseRegistry database;
    private final ServerDatabaseRegistry account;
    private final BooleanSupplier connected;
    final FileWebReader web;
    final Prototype wrapper;

    private final Map<String, LuaPage> pages = new ConcurrentHashMap<>();
    private final Map<UUID, LuaFileRef> refs = new ConcurrentHashMap<>();
    private final Map<String, LuaFileWatch> preloaded = new ConcurrentHashMap<>();
    private volatile boolean closed;

    LuaFileRuntime(LuaSession source, DatabaseRegistry database) {
        module = source.module;
        account = source.account;
        connected = source.connected;
        this.database = database;
        web = database.get(FileWeb.KEY, FileWebReader.class).orElseThrow(
                () -> new IllegalStateException("未注册本端文件网"));
        wrapper = kernel().compile("""
                enter()
                local function finish(ok, ...)
                    leave()
                    if not ok then error((...), 0) end
                    return ...
                end
                return finish(pcall(fn, ...))
                """, "@<import>");
    }

    boolean live() {
        if (closed || !connected.getAsBoolean()) return false;
        try { return account == null || account.account() != null; }
        catch (SecurityException | IllegalStateException expired) { return false; }
    }

    private CompletionStage<LuaFileWatch> retain(String path) {
        if (!live()) return CompletableFuture.failedFuture(new IllegalStateException("Lua 文件库已失效"));
        var mark = new DirtyMarkTransfer();
        return web.retainRoot(path, Source.class, mark).thenApply(node -> new LuaFileWatch(this, mark, node));
    }

    private LuaRefIndex.View index() {
        return ((DatabaseRegistryImpl) database).luaRefs();
    }

    private LuaRefIndex.Entry location(String path) {
        String pack = path.startsWith(ControlPack.KEY + ":")
                ? filesOf(database).get(ControlPack.KEY, ControlPack.class).orElseThrow().currentKey().orElseThrow()
                : "";
        return new LuaRefIndex.Entry(path, pack);
    }

    private LuaFileRef existing(UUID key, String path, RenderContext gui) {
        if (key == null) return null;
        var ref = refs.get(key);
        if (ref != null) {
            if (ref.isClosed() || ref.isClosing() || ref.isDestroyed() || !ref.session.accepting()) {
                throw new IllegalStateException("原 Lua Ref 已失效");
            }
            if (ref.watch == null || ref.session.gui != gui || web.getNode(path).orElse(null) != ref.watch.root) {
                throw new IllegalArgumentException("refKey 与入口文件或界面不匹配");
            }
            return ref;
        }
        if (gui != null || index().find(key).filter(location(path)::equals).isEmpty()) {
            throw new IllegalArgumentException("当前账号或入口没有对应的 refKey");
        }
        return null;
    }

    CompletionStage<LuaRef> open(String path, RenderContext gui, UUID key) {
        try {
            var known = existing(key, path, gui);
            if (known != null) return CompletableFuture.completedFuture(known);
        } catch (RuntimeException error) {
            return CompletableFuture.failedFuture(error);
        }
        var result = new CompletableFuture<LuaRef>();
        retain(path).whenComplete((watch, error) -> {
            if (error != null) {
                result.completeExceptionally(error);
                return;
            }
            executor().atBoundary(this, () -> {
                if (result.isCancelled()) throw new CancellationException();
                // 两个调用可能同时首次恢复。只在库边界发布一次，归还多余的根持有。
                var known = existing(key, path, gui);
                if (known != null) {
                    watch.close();
                    return known;
                }
                return attach(watch, gui, key);
            }).whenComplete((ref, failure) -> {
                if (failure != null) {
                    watch.close();
                    result.completeExceptionally(failure);
                } else if (!result.complete(ref) && key == null) ref.close();
            });
        });
        return result;
    }

    private LuaFileRef attach(LuaFileWatch watch, RenderContext gui, UUID key) {
        var ref = new LuaFileRef(this, watch, key);
        apply(watch, ref);
        register(ref, gui);
        if (gui == null && key == null) {
            try {
                index().add(ref.refKey(), location(watch.root.path()));
            } catch (RuntimeException failure) {
                ref.session.close();
                throw failure;
            }
        }
        return ref;
    }

    synchronized void register(LuaFileRef ref, RenderContext gui) {
        if (!live()) throw new IllegalStateException("Lua 文件库已关闭");
        ref.session = new LuaSession(module, ref, gui, account, connected);
        refs.put(ref.refKey(), ref);
    }

    /** 依赖在前。整组候选、共享访问分析和值树准备成功后才提交，编译错误不影响旧版本。 */
    LuaPage apply(LuaFileWatch watch, LuaFileRef ref) {
        requireBoundary();
        var plan = new LinkedHashMap<String, LuaPage.Image>();
        var image = stage(watch.root, watch.dirty, plan, new HashSet<>());
        try {
            if (image != image.instance().current) StaticAccess.analyze(kernel().state(), image);
        } catch (LuaError error) {
            throw new IllegalArgumentException("Lua 共享数据无效 " + watch.root.path(), error);
        }
        var changes = new ArrayList<Runnable>();
        LuaFileNode next = ref == null ? null : ref.root;
        if (ref != null && (next == null || next.image != image)) {
            next = LuaFileNode.prepare(ref, image, next, changes);
        }
        // 所有可能失败的步骤都已完成。确认这一轮仍然有效后，只发布已准备好的引用。
        if (!live() || !watch.current() || !database.markCleanIfCurrent(watch.dirty)) {
            throw new CancellationException("Lua 图在编译期间发生变化 " + watch.root.path());
        }
        publish(plan);
        if (ref != null) {
            synchronized (ref) {
                changes.forEach(Runnable::run);
                ref.root = next;
                ref.failure = null;
            }
            if (ref.session != null) ref.session.checkSource();
        }
        return image.instance();
    }

    private LuaPage.Image stage(WebNode<?> node, DirtyMarkTransfer mark, Map<String, LuaPage.Image> plan,
                                Set<String> visiting) {
        return stage(node, mark, plan, visiting, null);
    }

    // 宿主从文件网快照提供内嵌脚本。依赖仍通过同一张图和同一逻辑端代码库解析。
    LuaPage.Image embedded(WebNode<?> node, Source input, DirtyMarkTransfer mark, Map<String,LuaPage.Image> plan) {
        requireBoundary();
        var image = stage(node, mark, plan, new HashSet<>(), input);
        try {
            if (image != image.instance().current) StaticAccess.analyze(kernel().state(), image);
        } catch (LuaError error) {
            throw new IllegalArgumentException("内嵌 Lua 初始化失败 " + node.path(), error);
        }
        return image;
    }

    void publish(Map<String,LuaPage.Image> plan) {
        requireBoundary();
        plan.forEach((path, candidate) -> {
            var page = candidate.instance();
            page.current = candidate;
            page.failure = null;
            pages.put(path, page);
        });
    }

    private LuaPage.Image stage(WebNode<?> node, DirtyMarkTransfer mark, Map<String, LuaPage.Image> plan,
                                Set<String> visiting, Source embedded) {
        String path = node.path();
        var done = plan.get(path);
        if (done != null) return done;
        if (!visiting.add(path)) throw new IllegalArgumentException("Lua 循环导入 " + path);
        if (visiting.size() > executor().limits().dependencyDepthLimit()) {
            throw new IllegalArgumentException("Lua 导入层数超限 " + path);
        }
        var snapshot = node.read(mark);
        var input = embedded == null ? snapshot.data() : embedded;
        if (!(snapshot instanceof ImportWebNode.Snapshot<?> links) || !(input instanceof Source source)) {
            throw new IllegalArgumentException("不是 Lua 文件节点 " + path);
        }
        var imports = new LinkedHashMap<String, LuaInstance.Version>();
        var wiring = new LinkedHashMap<String, String>();
        for (var link : source.imports().entrySet()) {
            var child = Objects.requireNonNull(links.children().get(link.getKey()), "缺少导入 " + link.getKey());
            var dependency = stage(child, mark, plan, visiting);
            if (wiring.put(child.path(), link.getValue()) != null || imports.put(link.getValue(), dependency) != null) {
                throw new IllegalArgumentException("Lua 导入别名或目标重复 " + path);
            }
        }
        var page = pages.get(path);
        // 同名文件换包后属于另一物理节点，不能沿用上一包捕获的 local。
        if (page == null || page.origin != node) page = new LuaPage(this, path, node);
        try {
            var candidate = page.stage(source.source(), wiring, imports);
            visiting.remove(path);
            plan.put(path, candidate);
            return candidate;
        } catch (RuntimeException failure) {
            page.failure = failure;
            throw failure;
        }
    }

    private void requireBoundary() {
        if (!executor().atBoundary(this) || !live()) throw new IllegalStateException("Lua 页必须在所属库的安全边界装载");
    }

    @Override public LuaRef instantiateFile(String path) { return instantiateFile(path, null); }

    @Override public LuaRef instantiateFile(String path, RenderContext gui) {
        requireBoundary();
        var watch = retain(path).toCompletableFuture().join();
        try { return attach(watch, gui, null); }
        catch (RuntimeException | Error error) { watch.close(); throw error; }
    }

    @Override public LuaCodePage loadFiles(WebNode<?> root) {
        requireBoundary();
        var watch = retain(root.path()).toCompletableFuture().join();
        try {
            if (watch.root != root) throw new IllegalArgumentException("入口不属于当前库");
            var page = apply(watch, null);
            var previous = preloaded.put(root.path(), watch);
            if (previous != null) previous.close();
            return page;
        } catch (RuntimeException | Error error) { watch.close(); throw error; }
    }

    @Override public LuaRef instantiate(String name) {
        requireBoundary();
        var page = Objects.requireNonNull(load(name), "Lua 页未注册");
        if (page.current == null) throw new IllegalStateException("Lua 页尚未装载 " + name);
        var ref = new LuaFileRef(this, null, null);
        var changes = new ArrayList<Runnable>();
        ref.root = LuaFileNode.prepare(ref, page.current, null, changes);
        changes.forEach(Runnable::run);
        register(ref, null);
        return ref;
    }

    void reload(LuaPage page, String source, Map<String, String> wiring) {
        requireBoundary();
        var imports = new LinkedHashMap<String, LuaInstance.Version>();
        wiring.forEach((path, alias) -> {
            var child = load(path);
            if (child == null || child.current == null || reaches(child.current, page, new HashSet<>())
                    || imports.put(alias, child.current) != null) throw new IllegalArgumentException("无效的 Lua 导入 " + path);
        });
        try {
            var next = page.stage(source, wiring, imports);
            StaticAccess.analyze(kernel().state(), next);
            page.current = next;
            page.failure = null;
        } catch (LuaError | RuntimeException error) {
            page.failure = error;
            throw new IllegalArgumentException("无法装载 " + page.fileName(), error);
        }
    }

    private static boolean reaches(LuaInstance.Version root, LuaPage target, Set<LuaInstance> visited) {
        if (root.instance() == target) return true;
        if (!visited.add(root.instance())) return false;
        for (var child : root.instances().values()) if (reaches(child, target, visited)) return true;
        return false;
    }

    @Override public LuaModuleImpl module() { return module; }
    @Override public LuaKernelImpl kernel() { return module.kernel(); }
    @Override public LuaExecutorImpl executor() { return module.executor(); }
    @Override public LuaCodeLibrary library() { return this; }
    @Override public LuaRuntime runtime() { return this; }
    @Override @Deprecated public LuaMailbox mailbox() { throw new UnsupportedOperationException("Lua 采用事件键唤醒"); }

    @Override public boolean exists(String name) { return load(name) != null; }
    @Override public LuaPage load(String name) {
        if (name.isBlank()) throw new IllegalArgumentException("页名为空");
        return pages.get(name);
    }
    @Override public LuaPage create(String name) {
        requireBoundary();
        if (name.isBlank()) throw new IllegalArgumentException("页名为空");
        return pages.computeIfAbsent(name, key -> new LuaPage(this, key, null));
    }

    @Override public List<LuaRef> instances() { return List.copyOf(refs.values()); }
    @Override public LuaRef ref(String address) {
        return refs.values().stream().filter(ref -> ref.address().equals(address)).findFirst().orElse(null);
    }
    @Override public Optional<LuaRef> ref(UUID key) {
        return Optional.ofNullable(refs.get(key)).filter(r -> !r.isClosing() && !r.isClosed()).map(r -> r);
    }

    void remove(LuaFileRef ref) {
        if (!refs.remove(ref.refKey(), ref)) return;
        if (ref.watch != null && !closed && ref.session.gui == null && live()
                && (ref.isClosing() || ref.isDestroyed())) index().remove(ref.refKey());
        if (refs.isEmpty() && preloaded.isEmpty()) {
            pages.values().removeIf(page -> page.origin != null);
        }
    }

    @Override public void destroy(LuaRef ref) {
        if (ref.runtime() != this) throw new IllegalArgumentException("Ref 属于其他 Lua 库");
        ((LuaFileRef) ref).destroy();
    }

    @Override public synchronized void close() {
        closed = true;
        for (var ref : List.copyOf(refs.values())) ref.session.close();
        preloaded.values().forEach(LuaFileWatch::close);
        preloaded.clear();
        pages.clear();
    }

    @Override public List<LuaRef.Invocation> pendingCalls() { return executor().pending(this); }
    @Override public Snapshot snapshot() {
        requireBoundary();
        var saved = new LinkedHashMap<UUID, LuaRef.Snapshot>();
        for (var ref : refs.values()) {
            if (ref.watch != null && ref.session.gui == null) saved.put(ref.refKey(), ref.snapshot());
        }
        var calls = pendingCalls();
        return new Snapshot() {
            @Override public Map<UUID, LuaRef.Snapshot> refs() { return Map.copyOf(saved); }
            @Override public List<LuaRef.Invocation> pendingCalls() { return calls; }
        };
    }

    @Override public void restore(Snapshot snapshot) {
        if (!snapshot.refs().isEmpty() || !snapshot.pendingCalls().isEmpty()) {
            throw new UnsupportedOperationException("文件运行库尚未接入存档恢复");
        }
    }
    @Override public int replayPendingCalls() { return 0; }
}
