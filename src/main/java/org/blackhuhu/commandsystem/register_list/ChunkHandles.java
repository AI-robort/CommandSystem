package org.blackhuhu.commandsystem.register_list;

import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.subsystem.chunk.ChunkInfo;
import org.blackhuhu.commandsystem.api.subsystem.chunk.ChunkRequest;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.chunk.ChunkCommands.Grant;
import org.blackhuhu.commandsystem.database.chunk.TerrainStorage;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Map;

/** 两端读取固定在当前表。服务端写操作只接受系统指令选好的账号和来源。 */
public final class ChunkHandles {
    private ChunkHandles() {}

    @Version("1.0")
    @RegisterDataHandle(ChunkInfo.HANDLE)
    public static final class Terrain {
        private static DataHandle getHandle(DataTable table, DataObject request) {
            if (request != null) return table.handle(Map.of());
            var source = table.bridges(ChunkInfo.HANDLE, TerrainStorage.class);
            return table.handle(Map.of("visible", source.wrap("visible", () -> true, input -> input == null),
                    "read", source.wrap("read", () -> true, input -> input != null)));
        }
    }

    @Version("1.0")
    @RegisterDataHandle(value = ChunkRequest.HANDLE, side = Side.SERVER, localOnly = true,
            caller = RegisterDataHandle.Caller.SYSTEM)
    public static final class Requests {
        private static DataHandle getHandle(DataTable system, DataObject request) {
            if (request == null || request.values().size() != 1
                    || !(request.get("grant").map(field -> field.toJava(Object.class)).orElse(null) instanceof Grant grant)
                    || !grant.valid()) return system.handle(Map.of());
            var source = grant.target.bridges(ChunkInfo.HANDLE, TerrainStorage.class);
            return grant.target.handle(Map.of(
                    "request", source.wrap((store, active, data) -> store.request(active, grant, data),
                            grant::valid, input -> input != null),
                    "release", source.wrap((store, active, data) -> store.release(active, grant),
                            grant::valid, input -> input == null),
                    "status", source.wrap((store, active, data) -> store.status(active, grant),
                            grant::valid, input -> input == null)));
        }
    }
}
