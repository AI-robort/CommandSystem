package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.sub_system.lua.LuaModule;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaFrame;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaInstance;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaValueTable;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunSide;
import org.squiddev.cobalt.LuaTable;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;

/** 一份脚本环境的生命周期。发起调用与回调共用同一队列，监听不持有发起帧。 */
public final class LuaSession implements AutoCloseable {
    final LuaModuleImpl module;
    final LuaRef owner;
    final RenderContext gui;
    final ServerDatabaseRegistry account;
    final BooleanSupplier connected;
    final LinkedHashSet<LuaCall> pending = new LinkedHashSet<>();
    final Set<LuaListener> listeners = ConcurrentHashMap.newKeySet();
    final LuaCodeLibrary library;
    final Object group;
    // 只有当前队首使用这份分析。版本切换只发生在前一调用清理之后。
    LuaExecutorImpl.PreparedVersion prepared;
    boolean draining;
    private LuaTable environment;
    private volatile boolean closed;

    public static LuaSession open(BackendRegistry backend, LuaRef owner, RenderContext gui) {
        return new LuaSession(installed(backend), owner, gui);
    }

    /** 由服务端宿主在建立会话时注入本次授权视图，脚本不能指定其他账号。 */
    public static LuaSession forAccount(BackendRegistry backend, LuaRef owner, ServerDatabaseRegistry account,
                                        BooleanSupplier connected) {
        return new LuaSession(installed(backend), owner, null, Objects.requireNonNull(account), connected);
    }

    private static LuaModuleImpl installed(BackendRegistry backend) {
        var module = backend.get(LuaModule.KEY, LuaModule.class).orElseThrow(
                () -> new IllegalStateException("本端未注册 Lua 后端"));
        if (!(module instanceof LuaModuleImpl installed)) throw new IllegalStateException("Lua 后端不支持本执行环境");
        return installed;
    }

    LuaSession(LuaModuleImpl module, LuaRef owner, RenderContext gui) {
        this(module, owner, gui, null, () -> true);
    }

    LuaSession(LuaModuleImpl module, LuaRef owner, RenderContext gui, ServerDatabaseRegistry account,
                       BooleanSupplier connected) {
        this.module = module;
        this.owner = owner;
        this.gui = gui;
        this.account = account;
        this.connected = Objects.requireNonNull(connected);
        if (account != null && module.side() != RunSide.SERVER) throw new IllegalArgumentException("账号视图仅限服务端");
        if (gui != null && module.side() != RunSide.CLIENT) throw new IllegalArgumentException("界面仅限客户端");
        if (owner != null && owner.runtime().module() != module) throw new IllegalArgumentException("Ref 属于其他后端");
        library = owner == null ? null : Objects.requireNonNull(owner.library());
        if (library != null && library.runtime() != owner.runtime()) throw new IllegalArgumentException("Ref 代码库不匹配");
        if (!accepting()) throw new IllegalStateException("脚本来源已失效");
        group = account != null ? account.account().get(ServerDatabaseRegistry.ACCOUNT_ID, UUID.class)
                : library != null ? library : module;
        module.executor().attach(this);
    }

    boolean live() {
        try {
            if (closed || !connected.getAsBoolean() || gui != null && !gui.isOpen()) return false;
            if (account != null && account.account() == null) return false;
            return owner == null || !owner.isClosed() && !owner.isDestroyed();
        } catch (SecurityException | IllegalStateException expired) {
            return false;
        }
    }

    boolean accepting() {
        return live() && (owner == null || !owner.isClosing());
    }

    boolean acceptsListener(LuaInstance.Version version) {
        return accepting() && (owner == null || owner.version() == version);
    }

    void checkSource() {
        if (!live()) {
            close();
        } else if (owner != null) {
            boolean closing = owner.isClosing();
            if (!closing && owner instanceof LuaFileRef ref && ref.watch != null) ref.watch.poll(ref);
            if (!listeners.isEmpty()) {
                var current = closing ? null : owner.version();
                for (var listener : listeners) if (closing || listener.version != current) listener.stop();
            }
            if (closing) module.executor().drain(this);
        }
    }

    LuaTable environment() {
        if (environment == null) environment = owner == null ? module.kernel().environment() : owner.env();
        return environment;
    }

    /** 按本次来源异步持有文件网入口。返回的 Ref 有独立队列和订阅，结束使用时调用 ref.close()。 */
    public CompletionStage<LuaRef> instantiateFile(String path) {
        return instantiateFile(path, null);
    }

    /** 传入 ref.refKey() 复用本端、本账号和当前入口的实例。省略或传 null 创建独立实例。 */
    public CompletionStage<LuaRef> instantiateFile(String path, UUID refKey) {
        return module.files(this).open(path, gui, refKey);
    }

    /** 提交一段入口代码。结果通过帧取得，关闭此会话会取消其全部监听。 */
    public LuaFrame run(String source) {
        if (!accepting()) throw new IllegalStateException("脚本来源已失效");
        var frame = new LuaCall(this, null, Objects.requireNonNull(source), null, null);
        module.executor().submit(frame);
        return frame;
    }

    void callback(LuaListener listener, LuaValueTable node, LuaReply reply) {
        module.executor().submit(new LuaCall(this, node, null, listener, reply));
    }

    boolean closed() { return closed; }

    @Override public void close() {
        if (closed) return;
        closed = true;
        module.executor().detach(this);
    }

    void dispose() {
        closed = true;
        for (var listener : Set.copyOf(listeners)) listener.stop();
        if (owner instanceof LuaFileRef ref) ref.released();
        environment = null;
    }
}
