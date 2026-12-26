package org.blackhuhu.commandsystem.backend;

import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.database.cache.BakeBackend;
import org.blackhuhu.commandsystem.subsystem.bake.BakeBackendImpl;
import org.blackhuhu.commandsystem.api.subsystem.lua.LuaKernel;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterCommand;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.module.ModuleHandle;
import org.blackhuhu.commandsystem.backend.command.CommandDispatcher;
import org.blackhuhu.commandsystem.backend.command.CommandTree;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.registry.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.register_list.BackendMethodRegister;
import org.blackhuhu.commandsystem.subsystem.lua.LuaCodeLibrary;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.function.LongSupplier;

/** 注册表与指令树的生命周期一致。每个模块键只有一个句柄，所有玩家和系统共用。 */
public abstract sealed class BackendRegistryImpl implements BackendRegistry permits ClientBackend, ServerBackend {
    private final Map<String, ModuleHandle<? extends BackendMethod>> modules = new ConcurrentHashMap<>();
    private final CommandTree tree;
    private final Side side;
    private final Executor main;
    protected final CommandDispatcher dispatcher;
    private volatile boolean closed;
    private boolean stopping;
    private volatile BakeBackendImpl baking;

    BackendRegistryImpl(Side side, Executor main, LongSupplier clock) {
        this.side = side;
        this.main = main;
        tree = new CommandTree(side);
        BackendMethodRegister.install(side, this::registerBackend, this::registerDeclared);
        dispatcher = new CommandDispatcher(side, main, clock, tree, this::invoke);
    }

    private void registerDeclared(BackendMethodRegister.Declaration declaration) {
        var route = declaration.route();
        if (route.executor() == side) {
            var type = modules.get(route.key()).type();
            tree.register(route, type, declaration.resolve(type));
        } else {
            tree.registerProxy(route, declaration.location(), declaration.caller());
        }
    }

    public final CompletionStage<DataObject> function(CallIdentity identity, String input) {
        return dispatcher.execute(identity, input);
    }

    private CompletionStage<DataObject> invoke(String key, Function<BackendMethod, CompletionStage<DataObject>> call) {
        var handle = modules.get(key);
        if (BakeBackend.KEY.equals(key) && baking == null && handle.type() == BakeBackendImpl.class) baking();
        return handle.invoke(call::apply).whenComplete((ignored, failure) -> {
            if (closed) releaseOnStop(handle);
        });
    }

    /** 指令首次命中和管理器取得端口使用同一个后端句柄。 */
    @ApiStatus.Internal
    public static BakeBackendImpl baking(DatabaseRegistryImpl database) {
        var backend = backend(database.side());
        if (backend.database() != database) throw new IllegalStateException("本端数据库已更换");
        return backend.baking();
    }

    /** 公共资源变化只检查明确订阅了该来源的烘焙声明。 */
    @ApiStatus.Internal
    public static void resourcesChanged(DatabaseRegistryImpl database, List<List<String>> paths) {
        var snapshot = database.storages();
        for (var path : paths) {
            var entry = snapshot.get(path);
            if (entry != null && !entry.bakes().isEmpty()) {
                baking(database).resourcesChanged(paths);
                return;
            }
        }
    }

    private DatabaseRegistryImpl database() {
        var registry = side == Side.CLIENT ? ClientManager.getInstance().getRegistry()
                : ServerAccountManager.getInstance().getRegistry();
        return (DatabaseRegistryImpl) registry;
    }

    private synchronized BakeBackendImpl baking() {
        requireOpen();
        if (baking != null) return baking;
        var handle = modules.get(BakeBackend.KEY);
        if (handle == null || handle.type() != BakeBackendImpl.class)
            throw new IllegalStateException("本端未登记烘焙后端");
        var instance = (BakeBackendImpl) handle.get();
        instance.bind(database(), dispatcher, main);
        return baking = instance;
    }

    private static BackendRegistryImpl backend(Side side) {
        return switch (side) {
            case CLIENT -> (BackendRegistryImpl) ClientBackend.getInstance();
            case SERVER -> (BackendRegistryImpl) ServerBackend.getInstance();
            case COMMON -> throw new IllegalArgumentException("需要具体逻辑端");
        };
    }

    /** 逻辑端由数据库注册表指定，异步线程不能通过线程名或当前玩家推断。 */
    @ApiStatus.Internal
    public static LuaCodeLibrary bindLua(Side side, CompletionStage<Void> released) {
        return backend(side).bindLua(released);
    }

    private synchronized LuaCodeLibrary bindLua(CompletionStage<Void> released) {
        requireOpen();
        var handle = modules.get(LuaKernel.KEY);
        if (handle == null || !LuaKernel.class.isAssignableFrom(handle.type()))
            throw new IllegalStateException("本端未登记兼容的 Lua 核心");
        var library = new LuaCodeLibrary((LuaKernel) handle.get(), side, dispatcher);
        // 后端先收到停止事件。数据库释放本端代码库前，模块句柄一直被占用。
        handle.invoke(ignored -> released).whenComplete((ignored, failure) -> {
            if (closed) releaseOnStop(handle);
        });
        return library;
    }

    @Override public final synchronized void registerBackend(String key, Class<? extends BackendMethod> type) {
        requireOpen();
        if (key.isBlank() || modules.putIfAbsent(key, new ModuleHandle<>(type)) != null)
            throw new IllegalArgumentException("后端注册键为空或重复 " + key);
    }

    @Override public final synchronized void registerCommand(String template, String backendKey, Method method) {
        requireOpen();
        var owner = modules.get(backendKey);
        if (owner == null) throw new IllegalArgumentException("未知后端模块 " + backendKey);
        var spec = method.getDeclaredAnnotation(RegisterCommand.class);
        if (spec != null && spec.side() != side) throw new IllegalArgumentException("手动登记仅限本端指令");
        tree.register(new CommandTree.Route(backendKey, "manual", template, side, side), owner.type(), method);
    }

    @Override public final synchronized void update(String key, DataObject data) {
        requireOpen();
        var handle = modules.get(key);
        if (handle == null) throw new NoSuchElementException(key);
        handle.init(data.copy());
    }

    @Override public final synchronized boolean release(String key) {
        requireOpen();
        if (BakeBackend.KEY.equals(key) && baking != null) return false;
        var handle = modules.get(key);
        return handle != null && handle.release();
    }

    private void requireOpen() {
        if (stopping || closed) throw new IllegalStateException("后端注册表已关闭");
    }

    /** 在取得生命周期锁之前拦截工作线程自身的关闭请求，避免与主线程互等。 */
    final void checkStop() {
        var current = baking;
        if (current != null) current.checkStop();
    }

    protected final void close() {
        synchronized (this) {
            if (stopping || closed) return;
            checkStop();
            stopping = true;
        }
        if (baking != null) baking.close();
        closed = true;
        dispatcher.close();
        modules.values().forEach(BackendRegistryImpl::releaseOnStop);
    }

    private static void releaseOnStop(ModuleHandle<?> handle) {
        try {
            handle.release();
        } catch (RuntimeException failure) {
            System.getLogger(BackendRegistryImpl.class.getName())
                    .log(System.Logger.Level.WARNING, "关闭后端时保存失败 " + handle.type(), failure);
        }
    }
}
