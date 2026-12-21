package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.database.cache.BakeWorker;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatchService;
import org.blackhuhu.commandsystem.network.database.ServerSession;
import org.blackhuhu.commandsystem.database.server.AccountSavedData;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** 仅向测试提供事件驱动和后台状态，业务断言始终使用对外接口。 */
public final class ServerFixture {
    private ServerFixture() {}

    public static void start(AccountSavedData saved, Path cache, DataFileReader files, FileWatchService watcher) {
        ServerAccountManager.start(saved, cache, files, watcher);
    }

    public static void stop() { ServerAccountManager.stop(); }
    public static void ready() { ServerAccountManager.current().restoreRunning(ignored -> {}); }
    public static void login(UUID id) { ServerAccountManager.current().login(id); }
    public static void disconnect(UUID id) { ServerAccountManager.current().disconnect(id); }
    public static boolean destroy(UUID id) { return ServerAccountManager.current().destroy(id); }
    public static CompletionStage<Void> bake() { return ServerAccountManager.current().baking().bake(); }
    public static BakeWorker worker() { return ServerAccountManager.current().worker(); }

    public static ServerSession connect(UUID id, Consumer<Part> output, Executor main) {
        return ServerAccountManager.current().connect(id, output, main);
    }

    public static void onBindingChanged(Consumer<UUID> callback) {
        ServerAccountManager.current().onBindingChanged(callback);
    }
}
