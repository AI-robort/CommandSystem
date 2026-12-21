package org.blackhuhu.commandsystem.database;

import org.blackhuhu.commandsystem.api.database.handle.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

import java.util.Map;

@Version("1.10") @RegisterDataHandle("test:counter")
public final class TestCounterHandle {
    public static DataHandle getHandle(DataTable table, String key, DataObject request) {
        var storage = table.bridges(key, TestCounter.class);
        return table.handle(Map.of(
                "read", storage.wrap(TestCounter::read, () -> true),
                "add", storage.write(TestCounter::add, () -> true, args -> true)));
    }

    @Version("1.9") @RegisterDataHandle("test:counter")
    static class Previous {
        static DataHandle getHandle(DataTable table, DataObject request) {
            throw new AssertionError("游戏中调用了低版本的计数句柄");
        }
    }

    @Version("1.0") @RegisterDataHandle("test:config")
    public static final class Config {
        static DataHandle getHandle(DataTable table, String key, DataObject request) {
            return TestCounterHandle.getHandle(table, key, request);
        }
    }
}
