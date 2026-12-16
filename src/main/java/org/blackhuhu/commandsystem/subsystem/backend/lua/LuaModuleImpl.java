package org.blackhuhu.commandsystem.subsystem.backend.lua;

import net.neoforged.neoforge.server.ServerLifecycleHooks;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.backend.BuildModule;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.subsystem.backend.build_config.BuildSession;
import org.blackhuhu.commandsystem.api.sub_system.lua.LuaModule;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionRegistry;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunSide;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.register_list.AutoRegistryHandler;
import org.blackhuhu.commandsystem.register_list.LuaApiHostRegister;
import org.blackhuhu.commandsystem.subsystem.backend.command.BackendBinding;
import org.blackhuhu.commandsystem.util.Side;

import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Executor;

/** 每个后端惰性创建一套宿主与执行环境。初始化数据中不携带可伪造的调用来源。 */
@Version("1.0.0")
@BackendMethod(key = LuaModule.KEY, side = Side.COMMON)
public final class LuaModuleImpl implements LuaModule, BackendBinding, BuildModule {
    private final List<LuaApiHostRegister.Host> declarations;
    private final Executor mainThread;
    private volatile BackendRegistry backend;
    private RunSide side;
    private LuaKernelImpl kernel;
    private LuaExecutorImpl executor;
    private LuaFunctionRegistryImpl functions;
    private final Map<BuildSession, LuaBuild> builds = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<Object, LuaFileRuntime> libraries = new HashMap<>();
    private boolean closed;

    public LuaModuleImpl() {
        this(null, null);
    }

    LuaModuleImpl(List<LuaApiHostRegister.Host> hosts, Executor mainThread) {
        this.declarations = hosts;
        this.mainThread = mainThread;
    }

    @Override public synchronized void init(DataObject data) {
        Objects.requireNonNull(data);
        if (closed) throw new IllegalStateException("Lua 模块已关闭");
    }

    @Override public synchronized void bind(Side logicalSide, BackendRegistry owner) {
        Objects.requireNonNull(owner);
        if (closed || logicalSide == Side.COMMON) throw new IllegalStateException("需要有效的逻辑端");
        if (backend != null) {
            if (owner != backend || !side.name().equals(logicalSide.name())) throw new IllegalStateException("不能跨端复用 Lua 模块");
            return;
        }
        side = RunSide.valueOf(logicalSide.name());
        var hosts = declarations != null ? declarations : AutoRegistry.isReady()
                ? AutoRegistryHandler.luaHosts(logicalSide) : LuaApiHostRegister.builtins().hosts(logicalSide);
        kernel = new LuaKernelImpl();
        executor = new LuaExecutorImpl(this);
        try {
            functions = new LuaFunctionRegistryImpl(this, hosts);
            new LuaAssemblerImpl(side).assemble(this);
            backend = owner;
        } catch (RuntimeException | Error failure) {
            executor.close();
            throw failure;
        }
    }

    /** 入口只预热源码及依赖，不创建 Ref、不运行脚本，也不占用调用帧。 */
    @Override public java.util.concurrent.CompletionStage<Void> build(Build build, Cache cache) {
        var owner = BuildSession.owner(build);
        var entry = build.read("lua", "main");
        if (entry.isEmpty()) {
            var old = builds.remove(owner);
            if (old != null) old.close();
            return java.util.concurrent.CompletableFuture.completedFuture(null);
        }
        var files = builds.computeIfAbsent(owner, session -> {
            var next = new LuaBuild(session);
            session.onClose(() -> {
                builds.remove(session, next);
                next.close();
            });
            return next;
        });
        return files.load(entry.get().path());
    }

    Executor minecraft() {
        if (mainThread != null) return mainThread;
        if (side == RunSide.CLIENT) return Client.thread();
        return Objects.requireNonNull(ServerLifecycleHooks.getCurrentServer(), "服务端尚未运行");
    }

    private static final class Client {
        static Executor thread() { return net.minecraft.client.Minecraft.getInstance(); }
    }

    BackendRegistry backend() { return Objects.requireNonNull(backend, "Lua 尚未绑定后端"); }

    synchronized LuaFileRuntime files(LuaSession source) {
        if (closed || !source.accepting() || source.module != this) throw new IllegalStateException("脚本来源已失效");
        if (side == RunSide.SERVER && source.account == null) throw new IllegalStateException("服务端加载文件需要账号绑定");
        Object key = source.account == null ? this : source.group;
        var library = libraries.get(key);
        if (library == null || !library.live()) {
            if (library != null) library.close();
            var database = source.account != null ? source.account :
                    org.blackhuhu.commandsystem.network.database.DatabaseNetwork.client();
            library = new LuaFileRuntime(source, database);
            libraries.put(key, library);
        }
        return library;
    }

    synchronized void closeFiles() {
        libraries.values().forEach(LuaFileRuntime::close);
        libraries.clear();
    }

    @Override public RunSide side() { return side; }
    @Override public LuaFunctionRegistry functions() { return functions; }
    @Override public LuaKernelImpl kernel() { return kernel; }
    @Override public LuaExecutorImpl executor() { return executor; }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
    @Override public void saveOnRelease() { close(); }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        builds.values().forEach(LuaBuild::close);
        builds.clear();
        closeFiles();
        if (executor != null) executor.close();
    }
}
