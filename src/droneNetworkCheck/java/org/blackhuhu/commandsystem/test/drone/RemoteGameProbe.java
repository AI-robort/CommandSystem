package org.blackhuhu.commandsystem.test.drone;

import net.minecraft.server.level.ServerPlayer;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.backend.command.CommandFrame;
import org.blackhuhu.commandsystem.api.backend.command.CommandSource;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.bridge.DataHandle;
import org.blackhuhu.commandsystem.api.database.bridge.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaFrame;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.subsystem.backend.lua.LuaSession;
import org.blackhuhu.commandsystem.subsystem.database.DirtyListeners;
import org.blackhuhu.commandsystem.subsystem.database.bridge.BridgeValue;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** 只随独立服检查器装配。双方各自通过真实 Lua 会话调用另一端，不共享测试数据。 */
public final class RemoteGameProbe {
    private abstract static class Base implements Module {
        public void init(DataObject data) {}
        public void saveOnRelease() {}
        public boolean has(String key, Class<?> type, Class<?>... others) { return false; }
        public <T> Optional<T> get(String key, Class<T> type, Class<?>... others) { return Optional.empty(); }
        public boolean release(String key) { return false; }
    }

    @Version("1") @RegisterDatabase(key = "wiretest", side = Side.COMMON)
    public static final class Store extends Base {
        private final DirtyListeners listeners = new DirtyListeners();
        private final List<DataHandle> issued = new ArrayList<>();
        private BridgeValue value;
        private int reads, writes;

        @Override public void init(DataObject empty) {
            value = new BridgeValue(empty.with("value", 0), next -> writes++, listeners::markDirty);
        }

        @RegisterDataHandle(key = "selection")
        private DataHandle selection(CommandFrame frame, DataObject request) {
            var id = frame.source().accountId().orElseThrow().toString();
            var scope = request.with("owner", id);
            return frame.database().handle()
                    .bind("watch", scope, (data, dirty) -> {
                        if (dirty == null) throw new IllegalStateException("缺少对端本地监听");
                        listeners.add(dirty);
                        reads++;
                        return value.get().with("owner", id);
                    })
                    .bind("set", scope, data -> {
                        value.set(data);
                        return data.with("owner", id);
                    })
                    .bind("inspect", scope, data -> value.get().with("reads", reads).with("writes", writes)
                            .with("closed", issued.size() == 3 && issued.stream().allMatch(DataHandle::isClosed)))
                    .build();
        }
    }

    private static DataObject echo(CommandFrame frame, DataObject args, Side caller) {
        if (frame.source().side() != caller || frame.depth() != 0 || !args.getString("text").equals("hello world")
                || args.getList("list").size() != 3) throw new IllegalArgumentException("原文或发起端不匹配");
        if (caller == Side.CLIENT) {
            if (frame.source().kind() != CommandSource.Kind.PLAYER || !frame.server().orElseThrow().isSameThread()
                    || !frame.player().orElseThrow().getUUID().equals(frame.source().id()))
                throw new SecurityException("服务端身份错误");
        } else if (frame.source().kind() != CommandSource.Kind.LOCAL || frame.player().isPresent())
            throw new SecurityException("客户端来源错误");
        return args.with("owner", frame.source().accountId().orElseThrow().toString())
                .with("code", "NESTED").with("body", "网".repeat(26000));
    }

    private static DataObject watch(CommandFrame frame, DataObject args, DirtyMarkTransfer mark) {
        var handle = frame.database().open("wiretest:selection", args);
        var database = frame.player().map(player -> (org.blackhuhu.commandsystem.api.database.DatabaseRegistry)
                DatabaseNetwork.server(player.server).forPlayer(player.getUUID()))
                .orElseGet(DatabaseNetwork::client);
        var store = (Store) database.get("wiretest", Module.class).orElseThrow();
        store.issued.add(handle);
        return handle.call("watch", args, mark);
    }

    private static CompletionStage<DataObject> update(CommandFrame frame, DataObject args) {
        try (var h = frame.database().open("wiretest:selection", args)) {
            var result = h.call("set", args);
            return frame.afterCommit(() -> CompletableFuture.completedFuture(result));
        }
    }

    private static DataObject inspect(CommandFrame frame, DataObject args) {
        try (var h = frame.database().open("wiretest:selection", args)) {
            return h.call("inspect", args);
        }
    }

    @Version("1") @BackendMethod(key = "wire_server", side = Side.SERVER)
    public static final class AtServer extends Base {
        @Command(template = "toServer echo <text:string> [list]", side = Side.CLIENT)
        DataObject ping(CommandFrame f, DataObject a) { return echo(f, a, Side.CLIENT); }
        @Command(template = "toServer watch", side = Side.CLIENT)
        DataObject query(CommandFrame f, DataObject a, DirtyMarkTransfer mark) { return watch(f, a, mark); }
        @Command(template = "toServer set <value:long>", side = Side.CLIENT)
        CompletionStage<DataObject> set(CommandFrame f, DataObject a) { return update(f, a); }
        @Command(template = "toServer inspect", side = Side.CLIENT)
        DataObject status(CommandFrame f, DataObject a) { return inspect(f, a); }
        @Command(template = "toServer deny", side = Side.CLIENT)
        DataObject deny(DataObject a) { throw new SecurityException("不应公开"); }
    }

    @Version("1") @BackendMethod(key = "wire_client", side = Side.CLIENT)
    public static final class AtClient extends Base {
        @Command(template = "toClient echo <text:string> [list]", side = Side.SERVER)
        DataObject ping(CommandFrame f, DataObject a) {
            if (!net.minecraft.client.Minecraft.getInstance().isSameThread()) throw new AssertionError("客户端线程错误");
            return echo(f, a, Side.SERVER);
        }
        @Command(template = "toClient watch", side = Side.SERVER)
        DataObject query(CommandFrame f, DataObject a, DirtyMarkTransfer mark) { return watch(f, a, mark); }
        @Command(template = "toClient set <value:long>", side = Side.SERVER)
        CompletionStage<DataObject> set(CommandFrame f, DataObject a) { return update(f, a); }
        @Command(template = "toClient inspect", side = Side.SERVER)
        DataObject status(CommandFrame f, DataObject a) { return inspect(f, a); }
        @Command(template = "toClient deny", side = Side.SERVER)
        DataObject deny(DataObject a) { throw new SecurityException("不应公开"); }
    }

    private final LuaSession session;
    private final String prefix;
    private final UUID account;
    private LuaFrame frame;
    private int step, ticks;
    private boolean finished;

    RemoteGameProbe(ServerPlayer player, UUID account) {
        this.account = account;
        this.prefix = player == null ? "toServer" : "toClient";
        session = player == null ? LuaSession.open(DatabaseNetwork.clientBackend(), null, null)
                : DatabaseNetwork.serverLua(player, null);
    }

    boolean poll() throws IOException {
        if (finished) return true;
        if (++ticks > 450) throw new AssertionError(prefix + " timeout step=" + step);
        if (frame != null) {
            if (!frame.isDone()) return false;
            if (frame.state() != LuaFrame.State.DONE) throw new AssertionError(prefix + " step=" + step, frame.error());
            var reply = frame.result().toJava();
            if (!"WAIT".equals(reply)) {
                if (!"OK".equals(reply)) throw new AssertionError(prefix + " step=" + step + " " + reply);
                step++;
            }
        }
        String source = switch (step) {
            case 0 -> """
                    pre = '%s '
                    owner = '%s'
                    local reply = command.exec(pre .. 'echo "hello world" [1,2,{"nested":true}]')
                    if reply.code == 'UNAVAILABLE' then return 'WAIT' end
                    if reply.code ~= 'SUCCESS' then return reply.code end
                    assert(reply.data.owner == owner and reply.data.code == 'NESTED')
                    assert(#reply.data.body == 78000 and reply.data.list[3].nested)
                    local rejected = command.exec(pre .. 'deny')
                    assert(rejected.code == 'FORBIDDEN' and rejected.data == nil)
                    seen = ''
                    stop = command.exec(pre .. 'watch', function(r)
                        if r.code ~= 'SUCCESS' or r.data.owner ~= owner then seen = 'ERR' .. r.code
                        else seen = seen .. tostring(r.data.value) end
                    end)
                    return 'OK'
                    """.formatted(prefix, account);
            case 1, 3, 5 -> """
                    if seen == '%s' then return 'OK' end
                    if seen == '%s' then return 'WAIT' end
                    return 'unexpected:' .. seen
                    """.formatted("012".substring(0, step / 2 + 1), "012".substring(0, step / 2));
            case 2, 4 -> """
                    local r = command.exec(pre .. 'set %d')
                    if r.code ~= 'SUCCESS' then return r.code end
                    assert(r.data.owner == owner and r.data.value == %d)
                    return 'OK'
                    """.formatted(step / 2, step / 2);
            case 6 -> """
                    stop() stop()
                    flow.sleep(4, 'ticks')
                    local r = command.exec(pre .. 'set 3')
                    assert(r.code == 'SUCCESS')
                    flow.sleep(6, 'ticks')
                    local info = command.exec(pre .. 'inspect')
                    assert(info.code == 'SUCCESS' and info.data.value == 3)
                    assert(info.data.closed and info.data.reads == 3 and info.data.writes == 3)
                    assert(seen == '012')
                    return 'OK'
                    """;
            default -> null;
        };
        if (source != null) {
            frame = session.run(source);
            return false;
        }
        String info = "COMMAND " + prefix + " account=" + account + " echoBytes=78000 nested=true denied=FORBIDDEN"
                + " watch=0,1,2 afterStop=3 reads=3 writes=3 closed=true";
        if (prefix.equals("toClient")) DroneServerProbe.log(info);
        else DroneClientProbe.log(info);
        session.close();
        return finished = true;
    }
}
