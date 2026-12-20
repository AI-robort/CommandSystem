package org.blackhuhu.commandsystem.database.client;

import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.database.network.ClientSession;

import java.nio.file.Path;
import java.util.function.Consumer;

/** 独立 JVM 测试中替代客户端启动、接入连接和关闭事件。 */
public final class ClientFixture {
    private ClientFixture() {}

    public static void start(Path cache, DataFileReader files) {
        ClientManager.start(cache, files, null);
    }

    public static ClientSession connect(Consumer<Part> output) {
        return ClientManager.current().connect(output);
    }

    public static void stop() { ClientManager.stop(); }
}
