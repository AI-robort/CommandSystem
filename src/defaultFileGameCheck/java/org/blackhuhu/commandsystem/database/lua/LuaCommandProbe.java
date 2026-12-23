package org.blackhuhu.commandsystem.database.lua;

import net.minecraft.core.BlockPos;
import org.blackhuhu.commandsystem.api.backend.CommandFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterBackend;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterCommand;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** 只随隔离游戏加载。脚本只接触命令的文本和结果。 */
public abstract class LuaCommandProbe implements BackendMethod {
    @Override public void init(DataObject data) {}
    @Override public void saveOnRelease() {}
    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public boolean release(String key) { return false; }

    static CompletionStage<DataObject> report(CommandFrame frame, DataObject input) {
        if (Thread.currentThread().getName().startsWith("CommandSystem-Lua-"))
            throw new AssertionError("在 Lua 线程直接执行了后端指令");
        var actor = frame.getIdentity();
        var name = actor instanceof CallIdentity.PlayerIdentity player ? player.playerUuid().toString() : "system";
        return CompletableFuture.completedStage(input.withLocal("actor", name).withLocal("side", Side.current().name()));
    }

    @Version("1.0") @RegisterBackend(key = "test:lua-client", side = Side.CLIENT)
    public static final class Client extends LuaCommandProbe {
        @RegisterCommand(template = "lua-check who", side = Side.CLIENT)
        private CompletionStage<DataObject> who(CommandFrame frame, DataObject input) { return report(frame, input); }

        @RegisterCommand(template = "lua-check client <n:long>", side = Side.SERVER)
        private CompletionStage<DataObject> receive(CommandFrame frame, DataObject input) {
            return report(frame, input);
        }
    }

    @Version("1.0") @RegisterBackend(key = "test:lua-server", side = Side.SERVER)
    public static final class Server extends LuaCommandProbe {
        @RegisterCommand(template = "lua-check who", side = Side.SERVER)
        private CompletionStage<DataObject> who(CommandFrame frame, DataObject input) { return report(frame, input); }

        @RegisterCommand(template = "lua-check args <n:long> {options} [items]", side = Side.SERVER)
        private CompletionStage<DataObject> args(CommandFrame frame, DataObject input) { return report(frame, input); }

        @RegisterCommand(template = "lua-check private", side = Side.SERVER)
        private CompletionStage<DataObject> privateData(CommandFrame frame, DataObject input) {
            return CompletableFuture.completedStage(input.withLocal("child", input.withLocal("frame", frame)));
        }

        @RegisterCommand(template = "lua-check position", side = Side.SERVER)
        private CompletionStage<DataObject> position(DataObject input) {
            var child = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("pos", BlockPos.ZERO));
            return CompletableFuture.completedStage(input.withLocal("child", child));
        }

        @RegisterCommand(template = "lua-check failure", side = Side.SERVER)
        private CompletionStage<DataObject> failure(DataObject input) {
            return CompletableFuture.completedStage(input.withLocal("errorCode", "TEST_BUSINESS")
                    .withLocal("reason", "业务拒绝"));
        }

        @RegisterCommand(template = "lua-check empty", side = Side.SERVER)
        private CompletionStage<DataObject> empty(DataObject input) { return CompletableFuture.completedStage(input); }

        private CompletionStage<luaRef> script(CallIdentity identity) {
            var request = new org.blackhuhu.commandsystem.util.data_object.DataObject(
                    Map.of("path", "lua-check/commands.lua", "luaID", "commands"));
            var handle = ServerAccountManager.getInstance().call(identity, "lua_instance", request);
            return handle.get("read", null).toCompletableFuture()
                    .thenApplyAsync(reply -> reply.get("ref").orElseThrow().toJava(luaRef.class));
        }

        private CompletionStage<DataObject> forward(CallIdentity identity, String function, String command) {
            var argument = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("text", command));
            return script(identity).thenComposeAsync(ref -> ref.call(function, java.util.List.of(argument.get("text").orElseThrow())),
                            Thread::startVirtualThread)
                    .thenApply(values -> values.getFirst().toJava(DataObject.class));
        }

        @RegisterCommand(template = "lua-check borrowed", side = Side.SERVER)
        private CompletionStage<DataObject> borrowed(DataObject input) {
            return forward(new CallIdentity.SystemIdentity() {}, "delayed", "lua-check who");
        }

        @RegisterCommand(template = "lua-check fallback", side = Side.SERVER)
        private CompletionStage<DataObject> fallback(CommandFrame frame, DataObject input) {
            // 缺少 path 的申请会被拒绝。随后换线程取系统 Ref，再从非法函数名的失败回调中发指令。
            var denied = ServerAccountManager.getInstance().call(frame.getIdentity(), "lua_instance", input);
            var text = input.withLocal("text", "lua-check who").get("text").orElseThrow();
            return denied.get("read", null).thenComposeAsync(answer -> {
                if (answer.get("errorCode").isEmpty()) throw new AssertionError("无路径的申请应被拒绝");
                return script(new CallIdentity.SystemIdentity() {}).thenComposeAsync(ref ->
                        ref.call("", java.util.List.of()).exceptionallyComposeAsync(error ->
                                ref.get("missing").thenComposeAsync(ignored ->
                                        ref.call("send", java.util.List.of(text)))));
            }).thenApply(values -> values.getFirst().toJava(DataObject.class));
        }

        private CompletableFuture<DataObject> held;

        @RegisterCommand(template = "lua-check hold", side = Side.SERVER)
        private CompletionStage<DataObject> hold(DataObject input) {
            if (held != null) throw new AssertionError("重复挂起指令");
            return held = new CompletableFuture<>();
        }

        @RegisterCommand(template = "lua-check pending", side = Side.SERVER)
        private CompletionStage<DataObject> pending(DataObject input) {
            return CompletableFuture.completedStage(input.withLocal("waiting", held != null));
        }

        @RegisterCommand(template = "lua-check release", side = Side.SERVER)
        private CompletionStage<DataObject> releaseCommand(DataObject input) {
            var reply = held;
            held = null;
            return CompletableFuture.completedStage(input.withLocal("released",
                    reply != null && reply.complete(input.withLocal("secret", true))));
        }

        @RegisterCommand(template = "lua-check ask <n:long>", side = Side.CLIENT)
        private CompletionStage<DataObject> roundTrip(CommandFrame frame, DataObject input) {
            return forward(frame.getIdentity(), "delayed", "lua-check client " + input.get("n").orElseThrow().toJava(Long.class))
                    .thenApply(reply -> reply.withLocal("server", true));
        }

        @RegisterCommand(template = "lua-check depth <n:long>", side = Side.SERVER)
        private CompletionStage<DataObject> depth(CommandFrame frame, DataObject input) {
            var n = input.get("n").orElseThrow().toJava(Long.class);
            return n <= 0 ? report(frame, input) : forward(frame.getIdentity(), "delayed", "lua-check depth " + (n - 1));
        }

        @RegisterCommand(template = "lua-check remaining", side = Side.SERVER)
        private CompletionStage<DataObject> remaining(CommandFrame frame, DataObject input) {
            for (int i = 0; i < 1023; ++i) frame.call("lua-check empty");
            return forward(frame.getIdentity(), "lastTwo", "lua-check who");
        }

        @RegisterCommand(template = "lua-check detached", side = Side.SERVER)
        private CompletionStage<DataObject> detached(CommandFrame frame, DataObject input) {
            return script(frame.getIdentity()).thenApply(ref -> {
                ref.call("orphan", java.util.List.of());
                return input;
            });
        }
    }
}
