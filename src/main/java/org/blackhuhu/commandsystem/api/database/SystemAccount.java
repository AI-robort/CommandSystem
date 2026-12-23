package org.blackhuhu.commandsystem.api.database;

import org.blackhuhu.commandsystem.api.database.cache.BakeService;
import org.blackhuhu.commandsystem.api.database.table.DataTable;

public interface SystemAccount {
    DataTable getSystemAccount();

    /** 当前逻辑端管理器持有的静态数据烘焙入口，与具体账号无关。 */
    BakeService getBake();
}
