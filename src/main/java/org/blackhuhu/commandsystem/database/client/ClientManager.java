package org.blackhuhu.commandsystem.database.client;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.handle.CrossSideHandle;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatchService;
import org.blackhuhu.commandsystem.database.account.Binding;
import org.blackhuhu.commandsystem.database.account.DatabaseSide;
import org.blackhuhu.commandsystem.database.cache.SystemBaker;
import org.blackhuhu.commandsystem.database.network.ClientSession;
import org.blackhuhu.commandsystem.util.Side;

import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Consumer;

/** 客户端仅知道本地表和当前连接的玩家入口，不保存服务端账号 UUID。 */
public final class ClientManager extends DatabaseSide
        implements org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.ClientManager {
    private static volatile ClientManager instance;

    private volatile Binding player;
    private volatile CrossSideHandle connection;

    private ClientManager(Path cache, DataFileReader files, FileWatchService watcher) {
        super(Side.CLIENT, "system", cache, files, watcher);
        player = new Binding(newTable("player"), this);
    }

    /** 对外只返回用户定义的客户端接口。 */
    public static org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.ClientManager getInstance() {
        return current();
    }

    static ClientManager current() {
        var current = instance;
        if (current == null) throw new IllegalStateException("客户端数据库未运行");
        return current;
    }

    /** 仅由逻辑客户端启动事件装配。 */
    static synchronized void start(Path cache, DataFileReader files, FileWatchService watcher) {
        if (instance != null) throw new IllegalStateException("客户端数据库已启动");
        instance = new ClientManager(cache, files, watcher);
    }

    /** 停止发布当前实例，再释放本轮数据表和后台任务。 */
    static synchronized void stop() {
        var current = instance;
        instance = null;
        if (current != null) current.close();
    }

    @Override protected Binding localPlayer() { return player; }

    ClientSession connect(Consumer<Part> output) {
        return new ClientSession(this, this::bind, output);
    }

    SystemBaker baking() { return baking; }
    Optional<String> currentTask() { return worker.current(); }

    /** 返回客户端当前玩家正在使用的账号数据表。 */
    @Override public DataTable getPlayerAccount() { return player.table(); }

    @Override protected DataHandle requestRemote(String key, DataObject data) {
        var endpoint = connection;
        return endpoint == null ? super.requestRemote(key, data) : endpoint.getHandle(key, data);
    }

    /** 换号及断线只使玩家数据失效，系统表独立存活。 */
    private synchronized void bind(CrossSideHandle endpoint) {
        if (!system.valid()) return;
        connection = null;
        var previous = player;
        previous.revoke();
        discardCache(previous.table());
        release(previous.table());
        player = new Binding(newTable("player"), this);
        connection = endpoint;
    }

    @Override protected void close() {
        synchronized (this) {
            if (!player.valid()) return;
            connection = null;
            player.revoke();
        }
        release(player.table());
        super.close();
    }
}
