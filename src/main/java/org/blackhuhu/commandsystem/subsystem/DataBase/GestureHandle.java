package org.blackhuhu.commandsystem.subsystem.DataBase;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Map;

/** 为 GuiVM 签发本地手势解析桥。 */
@Version("1.0")
@RegisterDataHandle(value = "commandsystem:gestures", side = Side.CLIENT)
public final class GestureHandle {
    private GestureHandle() {}

    public static DataHandle getHandle(DataTable table, DataObject request) {
        var target = table.bridges(GestureStorage.KEY, GestureStorage.class);
        return table.handle(Map.of("resolve", target.wrap(GestureStorage::resolve, () -> true)));
    }
}
