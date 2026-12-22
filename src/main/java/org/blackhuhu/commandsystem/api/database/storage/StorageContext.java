package org.blackhuhu.commandsystem.api.database.storage;

import org.blackhuhu.commandsystem.api.Context;
import org.blackhuhu.commandsystem.api.database.table.DataNode;

/** 每次存储初始化单独创建。业务参数来自 data()，节点和读档入口由所属账号表提供。 */
public interface StorageContext extends Context {
    /** 本实例可以持有此节点直到释放。手动更新沿用原节点，重建获得新节点。 */
    DataNode node();

    /** 仅限当前同步 init 调用。首次创建或重建最多读档一次，手动更新时无操作。 */
    void load();
}
