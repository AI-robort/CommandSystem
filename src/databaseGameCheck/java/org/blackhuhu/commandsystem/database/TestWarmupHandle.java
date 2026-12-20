package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.handle.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Map;

@Version("2") @RegisterDataHandle(value = "test:warmup", side = Side.CLIENT)
public final class TestWarmupHandle {
    @Bake
    public static DataHandle getHandle(DataTable table, DataObject request) {
        var storage = table.bridges("test:counter", TestCounter.class);
        return table.handle(Map.of("slow", storage.wrap(TestCounter::warmup, () -> true)));
    }
}
