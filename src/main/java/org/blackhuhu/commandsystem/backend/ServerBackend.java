package org.blackhuhu.commandsystem.backend;

import org.blackhuhu.commandsystem.backend.command.CommandDispatcher;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;

import java.util.concurrent.Executor;
import java.util.function.LongSupplier;

/** 当前存档服务端唯一的后端注册表。 */
public final class ServerBackend extends BackendRegistryImpl
        implements org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.ServerBackend {
    private static volatile ServerBackend instance;

    private ServerBackend(Executor main, LongSupplier clock) {
        super(Side.SERVER, main, clock);
    }

    public static org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.ServerBackend getInstance() {
        var current = instance;
        if (current == null) throw new IllegalStateException("服务端后端未启动");
        return current;
    }

    /** 仅供逻辑端生命周期事件装配，外部调用只使用 getInstance 返回的接口。 */
    @ApiStatus.Internal
    public static final class Lifecycle {
        private Lifecycle() {}

        public static synchronized CommandDispatcher start(Executor main, LongSupplier clock) {
            if (instance != null) throw new IllegalStateException("后端已启动");
            instance = new ServerBackend(main, clock);
            return instance.dispatcher;
        }

        public static void stop() {
            var current = instance;
            if (current == null) return;
            current.checkStop();
            synchronized (Lifecycle.class) {
                if (instance != current) return;
                current.close();
                instance = null;
            }
        }
    }
}
