package org.blackhuhu.commandsystem.backend;

import net.minecraft.util.thread.BlockableEventLoop;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandChannel;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandMessage;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandRoute;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.backend.command.CommandRuntime;
import org.blackhuhu.commandsystem.backend.command.CommandWatch;
import org.blackhuhu.commandsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.invoke.MethodHandle;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** 每个逻辑端的后端模块表。直接查询与指令调用共享模块句柄和宿主绑定。 */
public class BackendRegistryImpl implements BackendRegistry.Networked, CommandWatch {
    private final Map<String, ModuleHandle<?>> modules = new ConcurrentHashMap<>();
    private final Side side;
    private final Supplier<Side> source;
    private volatile DataObject initData;
    final CommandRuntime commands;

    public BackendRegistryImpl(DataCodecRegistry objects, Supplier<Side> source, Supplier<ServerDatabaseRegistry> database) {
        this(Side.COMMON, objects, source, database);
    }

    public BackendRegistryImpl(Side side, DataCodecRegistry objects, Supplier<Side> source,
                               Supplier<ServerDatabaseRegistry> database) {
        this.side = Objects.requireNonNull(side);
        this.source = Objects.requireNonNull(source);
        commands = new CommandRuntime(side, objects, source, database, modules::get, this::bind, () -> initData != null);
    }

    @Override
    public synchronized void registerBackendMethod(String key, ModuleHandle<?> handle) {
        checkKey(key);
        Objects.requireNonNull(handle, "handle");
        if (initData != null) handle.init(initData);
        // 发布新句柄与禁用旧入口共用指令匹配的锁，已有调用继续持有原句柄。
        commands.updateModule(key, () -> modules.put(key, handle) != null);
    }

    @Override
    public synchronized void init(DataObject data) {
        Objects.requireNonNull(data, "data");
        modules.values().forEach(handle -> handle.init(data));
        initData = data;
    }

    @Override
    public boolean has(String key, Class<?> type, Class<?>... required) {
        return lookup(key, type, required) != null;
    }

    @Override
    public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) {
        ModuleHandle<?> handle = lookup(key, type, required);
        if (handle == null) return Optional.empty();
        try {
            var module = handle.get();
            bind(module);
            return Optional.of(type.cast(module));
        } catch (IllegalStateException failure) {
            throw new IllegalStateException("后端模块加载失败 " + key, failure);
        }
    }

    private void bind(Module module) {
        if (module instanceof BackendBinding binding) {
            binding.bind(side == Side.COMMON ? source.get() : side, this);
        }
    }

    private ModuleHandle<?> lookup(String key, Class<?> type, Class<?>[] required) {
        checkKey(key);
        ModuleHandle<?> handle = modules.get(key);
        boolean matches = matches(handle, type);
        for (Class<?> extra : required) matches &= matches(handle, extra);
        return matches ? handle : null;
    }

    private static boolean matches(ModuleHandle<?> handle, Class<?> type) {
        if (!type.isInterface()) throw new IllegalArgumentException("查询类型必须为接口 " + type);
        return handle != null && type.isAssignableFrom(handle.type());
    }

    private static void checkKey(String key) {
        if (key.isBlank()) throw new IllegalArgumentException("后端模块键不能为空");
    }

    @Override
    public boolean release(String key) {
        checkKey(key);
        ModuleHandle<?> handle = modules.get(key);
        if (handle == null || !handle.release()) return false;
        commands.closeModuleWatches(key);
        return true;
    }

    @Override
    public void saveOnRelease() {
        commands.close();
        modules.keySet().forEach(this::release);
    }

    // 指令入口沿用 BackendRegistry 契约，匹配、执行和订阅状态由本端的指令系统管理。
    @Override
    public void registerCommand(String template, String moduleKey, MethodHandle method) {
        commands.registerCommand(template, moduleKey, method);
    }

    public void registerDeclared(String template, String moduleKey, MethodHandle method) {
        commands.registerDeclared(template, moduleKey, method);
    }

    public void registerProxy(CommandRoute route) {
        commands.registerProxy(route);
    }

    @Override public boolean unregisterCommand(String template) { return commands.unregisterCommand(template); }

    @Override public CompletionStage<DataObject> execute(String input) { return execute(input, null); }

    @Override
    public CompletionStage<DataObject> execute(String input, DirtyMarkTransfer dirty) {
        return commands.execute(input, dirty);
    }

    public CompletionStage<DataObject> executeForAccount(ServerDatabaseRegistry database, String input,
                                                         DirtyMarkTransfer dirty) {
        return commands.executeForAccount(database, input, dirty);
    }

    public void attachLocal(DatabaseRegistryImpl database, BlockableEventLoop<?> clientThread) {
        commands.attachLocal(database, clientThread);
    }

    @Override
    public CommandChannel connect(CommandMessage.Open binding, CommandChannel.Peer peer) {
        return commands.connect(binding, peer);
    }

    public CompletionStage<DataObject> executeFromGui(RenderContext context, String input) {
        return executeFromGui(context, input, null);
    }

    public CompletionStage<DataObject> executeFromGui(RenderContext context, String input, DirtyMarkTransfer dirty) {
        return commands.executeFromGui(context, input, dirty);
    }

    public void closeFromGui(RenderContext context) { commands.closeFromGui(context); }
    @Override public boolean registered(DirtyMarkTransfer dirty) { return commands.registered(dirty); }
    @Override public boolean invalidated(DirtyMarkTransfer dirty) { return commands.invalidated(dirty); }
    @Override public boolean watching(DirtyMarkTransfer dirty) { return commands.watching(dirty); }
    @Override public void unwatch(DirtyMarkTransfer dirty) { commands.unwatch(dirty); }
    @Override public void onClose(DirtyMarkTransfer dirty, Runnable callback) { commands.onClose(dirty, callback); }
}
