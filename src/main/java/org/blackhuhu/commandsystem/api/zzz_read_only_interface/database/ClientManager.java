package org.blackhuhu.commandsystem.api.zzz_read_only_interface.database;

import org.blackhuhu.commandsystem.api.database.SystemAccount;
import org.blackhuhu.commandsystem.api.database.registry.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.table.DataTable;

/** 客户端账号管理。继承的注册、句柄调用和工厂查询均使用 {@link #getRegistry()} 返回的注册表。 */
public interface ClientManager extends SystemAccount, DatabaseRegistry {
    /** 返回本逻辑客户端持有的注册表。玩家和系统账号共用此表，与服务端独立。 */
    DatabaseRegistry getRegistry();

    /** 返回客户端当前玩家正在使用的账号数据表。 */
    DataTable getPlayerAccount();
}
