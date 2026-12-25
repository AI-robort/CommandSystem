package org.blackhuhu.commandsystem.database;

import net.minecraft.util.thread.BlockableEventLoop;
import org.blackhuhu.commandsystem.api.database.handle.CrossSideHandle;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.database.table.AccountPack;
import org.blackhuhu.commandsystem.database.table.TableShutdown;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 逻辑客户端的数据库入口。 */
public final class ClientManager extends AbstractDatabaseManager
        implements org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.ClientManager {
    private static volatile ClientManager instance;
    private record Player(AccountTable owner, AccountTable signed, CrossSideHandle connection) {}
    private final BlockableEventLoop<?> main;
    private final AccountTable system = local(true);
    private volatile Player player = player(null, null, null);

    private ClientManager(BlockableEventLoop<?> main) {
        super(Side.CLIENT);
        this.main = main;
    }

    public static org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.ClientManager getInstance() {
        var current = instance;
        if (current == null) throw new IllegalStateException("客户端数据库未启动");
        return current;
    }

    private AccountTable local(boolean system) { return table(null, system, Map.of(), () -> {}); }

    private Player player(CrossSideHandle connection, UUID playerId, String pack) {
        var table = table(null, false, AccountPack.initial(pack), () -> {});
        return new Player(table, table.bind(playerId), connection);
    }

    @Override public DataTable getPlayerAccount() { return player.owner; }
    @Override public DataTable getSystemAccount() { return system; }
    @Override DataHandle issueLocal(String key, DataObject data) {
        return IssuedHandle.issue(getRegistry(), player.signed, key, data, false);
    }

    @Override DataHandle issueRemote(String key, DataObject data) {
        var session = player.connection;
        return session == null ? IssuedHandle.reject("DISCONNECTED") : session.getHandle(key, data);
    }

    @ApiStatus.Internal
    public static final class Lifecycle {
        private Lifecycle() {}

        public static void resourcesChanged() {
            var current = instance;
            if (current != null) current.resourcesChanged();
        }

        public static void start() { start(null); }

        public static synchronized void start(BlockableEventLoop<?> main) {
            if (instance != null) throw new IllegalStateException("客户端数据库已启动");
            instance = new ClientManager(main);
        }

        /** 连接、换号与断连都换掉本地玩家表，不影响本端系统表和公共实例。 */
        public static void bind(CrossSideHandle session) {
            bind(session, null);
        }

        public static void bind(CrossSideHandle session, UUID playerId) {
            bind(session, playerId, null, false);
        }

        public static void bind(CrossSideHandle session, UUID playerId, String pack, boolean keepPlayer) {
            var current = instance;
            if (current == null) return;
            var previous = current.player;
            if (keepPlayer && session != null && previous.connection == session) {
                AccountPack.syncPlayer(previous.owner, pack);
                return;
            }
            var notify = previous.signed.revoke();
            current.player = current.player(session, playerId, pack);
            notify.run();
            TableShutdown.finish(List.of(previous.owner), current.main, Map.of());
        }

        public static void stop() {
            var current = instance;
            if (current == null) return;
            current.drainBake();
            synchronized (Lifecycle.class) {
                if (instance != current) return;
                instance = null;
                current.player.signed.revoke().run();
                TableShutdown.finish(List.of(current.player.owner, current.system), current.main, Map.of());
                current.closeRegistry();
            }
        }
    }
}
