package org.blackhuhu.commandsystem.api.database.handle;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.database.table.DataTable;

/** 注册到数据库注册表的句柄签发方法，可直接使用静态方法引用。 */
@FunctionalInterface
public interface DataHandleProvider {
    /**
     * 根据本次申请同步签发句柄。签发时不加载存储实例，也不执行数据桥。
     *
     * @param table 本次申请已选定的数据表
     * @param key 本次调用命中的句柄注册键
     * @param data 申请参数，无参时传 {@code null}
     * @return 包含获准数据桥的句柄，拒绝申请时返回带错误码且不含桥的句柄
     */
    DataHandle getHandle(DataTable table, String key, DataObject data);
}
