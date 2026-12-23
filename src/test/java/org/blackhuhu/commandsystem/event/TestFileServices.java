package org.blackhuhu.commandsystem.event;

import org.blackhuhu.commandsystem.util.Side;

/** 独立测试只启动正式的两端公共文件服务，不创建额外文件监听器。 */
public final class TestFileServices implements AutoCloseable {
    public TestFileServices() {
        FileWatchEvents.start(Side.SERVER);
        FileWatchEvents.start(Side.CLIENT);
    }

    @Override public void close() {
        FileWatchEvents.stop(Side.CLIENT);
        FileWatchEvents.stop(Side.SERVER);
    }
}
