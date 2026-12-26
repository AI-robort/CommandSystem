package org.blackhuhu.commandsystem.subsystem.chunk;

import org.blackhuhu.commandsystem.api.backend.CommandFrame;
import org.blackhuhu.commandsystem.api.subsystem.chunk.ChunkInfo;
import org.blackhuhu.commandsystem.api.subsystem.chunk.ChunkRequest;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterBackend;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterCommand;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterCommand.Caller;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;

import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

import static org.blackhuhu.commandsystem.backend.command.CommandResults.reject;

/** 区块管理的唯一外部写入口。原指令帧必须是本端系统，目标只决定记录写入哪张表。 */
@Version("1.0")
@RegisterBackend(key = "chunk", side = Side.SERVER)
@ApiStatus.Internal
public final class ChunkCommands implements BackendMethod {
    /** 仅在一次指令内交给注册句柄。没有可反序列化的凭据或公共构造器。 */
    public static final class Grant {
        public final AccountTable target;
        public final UUID player;
        public final String key;

        private Grant(AccountTable target, UUID player, String key) {
            this.target = target;
            this.player = player;
            this.key = key;
        }

        public boolean valid() {
            if (!target.valid()) return false;
            if (player == null) return true;
            try {
                return target.getAccount().equals(ServerAccountManager.getInstance().getAccountUuid(() -> player));
            } catch (NoSuchElementException | IllegalStateException gone) {
                return false;
            }
        }
    }

    @Override public void init(DataObject data) {}
    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public boolean release(String key) { return false; }
    @Override public void saveOnRelease() {}

    @RegisterCommand(template = "chunk request <data:object>", side = Side.SERVER, caller = Caller.SYSTEM)
    private CompletionStage<DataObject> request(CommandFrame frame, DataObject args) {
        return execute(frame, args, "request");
    }

    @RegisterCommand(template = "chunk status <data:object>", side = Side.SERVER, caller = Caller.SYSTEM)
    private CompletionStage<DataObject> status(CommandFrame frame, DataObject args) {
        return execute(frame, args, "status");
    }

    @RegisterCommand(template = "chunk release <data:object>", side = Side.SERVER, caller = Caller.SYSTEM)
    private CompletionStage<DataObject> release(CommandFrame frame, DataObject args) {
        return execute(frame, args, "release");
    }

    @RegisterCommand(template = "chunk read <data:object>", side = Side.SERVER, caller = Caller.SYSTEM)
    private CompletionStage<DataObject> read(CommandFrame frame, DataObject args) {
        return execute(frame, args, "read");
    }

    @RegisterCommand(template = "chunk visible <data:object>", side = Side.SERVER, caller = Caller.SYSTEM)
    private CompletionStage<DataObject> visible(CommandFrame frame, DataObject args) {
        return execute(frame, args, "visible");
    }

    private static UUID id(DataObject input, String key) {
        var field = input.get(key);
        if (field.isEmpty()) return null;
        var text = field.get().toJava(String.class);
        UUID value = UUID.fromString(text);
        if (!value.toString().equalsIgnoreCase(text)) throw new IllegalArgumentException("无效的 UUID");
        return value;
    }

    private static CompletionStage<DataObject> execute(CommandFrame frame, DataObject args, String operation) {
        if (!(frame.getIdentity() instanceof CallIdentity.SystemIdentity)) return reject("FORBIDDEN");
        try {
            var data = args.get("data").orElseThrow().toJava(DataObject.class);
            var account = id(data, "account");
            var player = id(data, "player");
            if (account != null && player != null) return reject("INVALID_ARGUMENT");
            var manager = ServerAccountManager.getInstance();
            if (player != null) account = manager.getAccountUuid(() -> player);
            var target = (AccountTable) (account == null ? manager.getSystemAccount() : manager.getDataTable(account));
            var body = data.without("account").without("player");
            if (operation.equals("read") || operation.equals("visible")) {
                if (operation.equals("visible") && !body.values().isEmpty()) return reject("INVALID_ARGUMENT");
                var handle = player == null ? target.issueLocal(ChunkInfo.HANDLE, null)
                        : manager.call((CallIdentity.PlayerIdentity) () -> player, ChunkInfo.HANDLE, null);
                return handle.get(operation, operation.equals("read") ? body : null);
            }

            var key = body.get("key").map(v -> v.toJava(String.class)).orElse(null);
            if (key == null && operation.equals("request")) key = UUID.randomUUID().toString();
            if (key == null || !operation.equals("request") && body.values().size() != 1)
                return reject("INVALID_ARGUMENT");
            var grant = new Grant(target, player, key);
            var permit = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("grant", grant));
            var handle = manager.call(frame.getIdentity(), ChunkRequest.HANDLE, permit);
            return handle.get(operation, operation.equals("request") ? body.without("key") : null);
        } catch (IllegalArgumentException invalid) {
            return reject("INVALID_ARGUMENT");
        } catch (NoSuchElementException missing) {
            return reject("NO_ACCOUNT");
        } catch (IllegalStateException closed) {
            return reject("UNAVAILABLE");
        }
    }
}
