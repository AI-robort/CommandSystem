package org.blackhuhu.commandsystem.api.database.network;

import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;

/** 一个实际连接的数据库通道，两个方向分别重组。 */
public interface DatabaseChannel extends AutoCloseable {
    void receive(Part part);
    void tick();
    @Override void close();
}
