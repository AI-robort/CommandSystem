package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaFunctionRegistry;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.RunSide;
import org.blackhuhu.commandsystem.subsystem.backend.command.CommandWatch;
import org.blackhuhu.commandsystem.subsystem.backend.command.BackendRegistryImpl;

import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** 每次调用或刷新都使用独立身份，GUI 只认原始上下文。 */
final class LuaCaller implements LuaFunctionRegistry.Context {
    private final LuaSession session;
    private final UUID id;
    private final boolean local;
    private final LuaListener listener;

    LuaCaller(LuaSession session, UUID id, boolean local, LuaListener listener) {
        this.session = session;
        this.id = id;
        this.local = local;
        this.listener = listener;
    }

    @Override public RunSide source() { return session.module.side(); }
    @Override public UUID callId() { return id; }
    @Override public Optional<LuaRef> ref() {
        var frame = session.module.executor().currentFrame();
        return local && frame != null && frame.callId().equals(id) ? Optional.ofNullable(session.owner) : Optional.empty();
    }
    @Override public OptionalInt guiKey() {
        return session.gui == null ? OptionalInt.empty() : OptionalInt.of(session.gui.guiVmId());
    }

    @Override public CompletionStage<DataObject> execute(String input) {
        return execute(input, null);
    }

    @Override public CompletionStage<DataObject> execute(String input, DirtyMarkTransfer dirty) {
        var current = session.module.executor().currentFrame();
        if (current != null && current.atomicDepth() != 0) {
            return CompletableFuture.failedFuture(new IllegalStateException("原子区间内不能提交指令"));
        }
        if (!session.live()) return CompletableFuture.failedFuture(new IllegalStateException("来源已失效"));
        Object origin = session.gui == null ? session.module.backend() : session.gui;
        if (dirty != null && listener != null && origin instanceof CommandWatch commands) listener.bind(commands, dirty);
        if (session.account != null) {
            return ((BackendRegistryImpl) origin).executeForAccount(session.account, input, dirty);
        }
        if (dirty == null) return session.gui == null ? session.module.backend().execute(input) : session.gui.execute(input);
        if (!(origin instanceof Command.Watch watch)) {
            return CompletableFuture.failedFuture(new IllegalStateException("此来源不支持监听"));
        }
        return watch.execute(input, dirty);
    }
}
