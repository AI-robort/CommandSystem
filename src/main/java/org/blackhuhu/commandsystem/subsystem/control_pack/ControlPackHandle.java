package org.blackhuhu.commandsystem.subsystem.control_pack;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.Bake;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.file_save.RootFileStorage;

import java.util.Map;

/** 签发只绑定功能键和本账号的存储目标，文件地址始终由执行端的清单决定。 */
@Version("1.0")
@RegisterDataHandle(ControlPack.KEY)
public final class ControlPackHandle {
    private ControlPackHandle() {}

    @Bake({"read", "client"})
    public static DataHandle getHandle(DataTable table, DataObject request) {
        var pack = table.bridges(RootFileStorage.KEY, RootFileStorage.class).child(ControlPack.KEY, ControlPack.class);
        if (request == null) {
            return table.handle(Map.of(
                    "current", pack.watch(ControlPack::current, () -> true),
                    "select", pack.write(ControlPack::select, () -> true,
                            data -> single(data, ControlPack.SELECTION) != null)));
        }

        String key = single(request, "key");
        if (key == null) return table.handle(Map.of());
        String feature = key.startsWith(":") ? key.substring(1) : key;
        if (feature.isBlank() || !feature.equals(feature.strip()) || feature.contains(":") ||
                feature.contains("/") || feature.contains("\\") || feature.equals(".") || feature.equals(".."))
            return table.handle(Map.of());

        // 正常读取使用执行端。补取桥只读服务端当前包的 client 分区，不允许传入任意分区名。
        return table.handle(Map.of(
                "read", pack.snapshot(feature, (storage, node, dirty) -> storage.read(node, feature, dirty), () -> true),
                "client", pack.snapshot(feature, (storage, node, dirty) -> storage.readClient(node, feature, dirty), () -> true)));
    }

    private static String single(DataObject data, String name) {
        return data != null && data.values().size() == 1 ? PackBuild.text(data, name) : null;
    }
}
