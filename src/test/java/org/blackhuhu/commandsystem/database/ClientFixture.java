package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatchService;
import org.blackhuhu.commandsystem.network.database.ClientSession;

import java.nio.file.Path;
import java.util.function.Consumer;

/** 独立 JVM 测试中替代客户端启动、接入连接和关闭事件。 */
public final class ClientFixture {
    private ClientFixture() {}

    public static void start(Path cache, DataFileReader files) {
        ClientManager.start(cache, files, null);
    }

    public static void start(Path cache, DataFileReader files, FileWatchService watcher) {
        ClientManager.start(cache, files, watcher);
    }

    public static java.util.concurrent.CompletionStage<Void> flush() {
        return ClientManager.current().worker().flush();
    }

    public static ClientSession connect(Consumer<Part> output) {
        return ClientManager.current().connect(output);
    }

    public static void stop() { ClientManager.stop(); }
}
