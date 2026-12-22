package org.blackhuhu.commandsystem.backend;

import org.blackhuhu.commandsystem.api.Context;
import org.blackhuhu.commandsystem.api.backend.CommandFrame;
import org.blackhuhu.commandsystem.api.backend.RegisterBackend;
import org.blackhuhu.commandsystem.api.backend.RegisterCommand;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.CommandFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.PlayerIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.SystemIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.util.Side;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** 仅加入隔离游戏测试。两端各自懒加载，跨端不传账号或身份对象。 */
abstract class BackendProbe implements BackendMethod {
    static final SystemIdentity SYSTEM = new SystemIdentity() {};
    boolean ready;
    @Override public void init(Context context) { ready = true; }
    @Override public void saveOnRelease() { ready = false; }
    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public boolean release(String key) { return false; }

    @Version("1.9") @RegisterBackend(key = "test:server", side = Side.SERVER)
    static class Old extends BackendProbe {
        @RegisterCommand(template = "probe inspect <slot:long>", side = Side.CLIENT)
        static void invalid() { throw new AssertionError("扫描了落选指令"); }
    }

    @Version("1.10") @RegisterBackend(key = "test:server", side = Side.SERVER)
    public static final class Server extends BackendProbe implements CommandFunction {
        @Override @RegisterCommand(template = "probe inspect <slot:long>", side = Side.CLIENT)
        public CompletionStage<DataObject> function(CommandFrame frame, DataObject input) {
            if (!ready || Side.current() != Side.SERVER) throw new AssertionError("服务端初始化或线程错误");
            var identity = (PlayerIdentity) frame.getIdentity();
            ServerAccountManager.getInstance().getAccountUuid(identity);
            long slot = input.get("slot").orElseThrow().toJava(Long.class);
            return frame.call("probe focus " + slot).thenApply(reply -> {
                if (!reply.get("player").orElseThrow().toJava(String.class).equals(identity.playerUuid().toString()))
                    throw new AssertionError("反向调用发给了另一个玩家");
                return reply.withLocal("server", true);
            });
        }

        @RegisterCommand(template = "probe system", side = Side.SERVER)
        CompletionStage<DataObject> system(CommandFrame frame, DataObject args) {
            if (!ready || !(frame.getIdentity() instanceof SystemIdentity) || Side.current() != Side.SERVER)
                throw new AssertionError("服务端系统调用错误");
            return CompletableFuture.completedFuture(args.withLocal("ok", true));
        }
    }
}
