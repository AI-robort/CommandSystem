package org.blackhuhu.commandsystem.database;

import net.minecraft.util.thread.BlockableEventLoop;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.handle.CrossSideHandle;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatchService;
import org.blackhuhu.commandsystem.database.account.Binding;
import org.blackhuhu.commandsystem.database.account.DatabaseSide;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.network.database.ClientSession;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** 客户端仅知道本地表和当前连接的玩家入口，不保存服务端账号 UUID。 */
public final class ClientManager extends DatabaseSide
        implements org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.ClientManager {
    private static volatile ClientManager instance;

    private volatile Binding player;
    private volatile CrossSideHandle connection;

    private ClientManager(Path config, DataFileReader files, FileWatchService watcher) {
        super(Side.CLIENT, "system", config, files, watcher);
        player = new Binding(newTable("player"), this);
    }

    /** 仅供客户端事件订阅类接线，不向业务调用方返回内部实例。 */
    @ApiStatus.Internal
    public abstract static class Lifecycle {
        protected static void startClient(Path config, DataFileReader files, FileWatchService watcher,
                                          BlockableEventLoop<?> loop) {
            start(config, files, watcher);
            current().gameThread(loop);
            current().baking.warmUp();
        }

        protected static Optional<String> currentTask() { return current().worker.current(); }
        protected static ClientSession connectClient(Consumer<Part> output) { return current().connect(output); }
        protected static void stopClient(ClientSession session, Consumer<BooleanSupplier> pump) {
            stop(session, pump);
        }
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
    static synchronized void start(Path config, DataFileReader files, FileWatchService watcher) {
        if (instance != null) throw new IllegalStateException("客户端数据库已启动");
        instance = new ClientManager(config, files, watcher);
    }

    /** 停止发布当前实例，再释放本轮数据表和后台任务。 */
    static void stop() { stop(null, null); }

    private static synchronized void stop(ClientSession session, Consumer<BooleanSupplier> pump) {
        var current = instance;
        instance = null;
        try {
            if (session != null) session.close();
        } finally {
            if (current != null) current.close(pump);
        }
    }

    @Override protected Binding localPlayer() { return player; }

    org.blackhuhu.commandsystem.api.database.cache.BakeWorker worker() { return worker; }

    ClientSession connect(Consumer<Part> output) {
        return new ClientSession(this, this::bind, output, worker);
    }

    /** 返回客户端当前玩家正在使用的账号数据表。 */
    @Override public DataTable getPlayerAccount() { return player.table(); }

    @Override protected DataHandle requestRemote(String key, DataObject data) {
        var endpoint = connection;
        return endpoint == null ? super.requestRemote(key, data) : endpoint.getHandle(key, data);
    }

    /** 换号及断线只使玩家数据失效，系统表独立存活。 */
    private synchronized void bind(CrossSideHandle endpoint) {
        if (instance != this || !system.valid()) return;
        connection = null;
        var previous = player;
        previous.revoke();
        discardCache(previous.table());
        // 连接切换立即作废旧授权。下一张表第一次加载时才等旧表写完同一目录的配置。
        var saved = previous.table().close().exceptionally(failure -> {
            System.getLogger(ClientManager.class.getName()).log(System.Logger.Level.ERROR,
                    "切换客户端账号时保存失败", failure);
            return null;
        });
        player = new Binding(newTable("player", saved.toCompletableFuture()), this);
        connection = endpoint;
    }

    @Override protected void close(Consumer<BooleanSupplier> pump) {
        synchronized (this) {
            connection = null;
        }
        var local = player.table();
        var shared = system.table();
        var drained = AccountTable.drainAll(List.of(local, shared));
        try {
            if (pump != null) pump.accept(drained::isDone);
            drained.join();
        } finally {
            player.revoke();
            system.revoke();
            try {
                CompletableFuture.allOf(local.close().toCompletableFuture(), shared.close().toCompletableFuture()).join();
            } finally {
                worker.close();
            }
        }
    }
}
