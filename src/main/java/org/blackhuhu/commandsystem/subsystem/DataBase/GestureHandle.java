package org.blackhuhu.commandsystem.subsystem.DataBase;

import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Map;

/** 一次申请只绑定操作表的来源。只有调用 resolve 时才加载规则并匹配输入。 */
@Version("1.0")
@RegisterDataHandle(value = GestureStorage.KEY, side = Side.CLIENT, localOnly = true)
public final class GestureHandle {
    private GestureHandle() {}

    public static DataHandle getHandle(DataTable table, DataObject request) {
        if (!(table instanceof AccountTable issuer) || request == null || request.values().size() != 1)
            return table.handle(Map.of());
        GestureSource source;
        try {
            source = GestureSource.bind(issuer, request);
        } catch (IllegalArgumentException invalid) {
            return table.handle(Map.of());
        }
        var target = table.bridges(GestureStorage.KEY, GestureStorage.class);
        return table.handle(Map.of("resolve", target.wrap((storage, active, input, dirty) ->
                storage.resolve(source, input, dirty), () -> true)));
    }
}
