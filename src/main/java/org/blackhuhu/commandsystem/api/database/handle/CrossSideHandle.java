package org.blackhuhu.commandsystem.api.database.handle;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;

/** 仅使用当前玩家连接。按本地协议同步生成镜像桥，服务端逐次核验。 */
@FunctionalInterface
public interface CrossSideHandle {
    DataHandle getHandle(String handleKey, DataObject request);
}
