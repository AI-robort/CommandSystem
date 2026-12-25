package org.blackhuhu.commandsystem.subsystem.control_pack;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs;
import org.blackhuhu.commandsystem.subsystem.file_save.defaults.BuildFiles;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Map;

/** 只从胜出清单提取可公开的元数据。浏览时不打开功能文件，也不执行包内代码。 */
record PackSummary(String key, String id, String uuid, String version, String name, String author,
                   boolean selectable) {
    static PackSummary of(PackBuild build) {
        var client = build.section(Side.CLIENT);
        var server = build.section(Side.SERVER);
        if (client == null && server != null) return null;
        var info = info(build);
        String id = build.key().substring(0, build.key().indexOf('#'));
        String uuid = build.key().substring(id.length() + 1);
        return new PackSummary(build.key(), id, uuid, build.version(),
                text(info, "name", id), text(info, "author", ""), declared(client) && declared(server));
    }

    // 只反映两端的入口声明。后续正式选包仍需在服务端复核文件与权限。
    private static boolean declared(DataObject section) {
        if (section == null || section.values().isEmpty()) return false;
        for (var field : section.values().values()) {
            if (field.current().isNull() || !(field.toJava(Object.class) instanceof String path)
                    || !BuildFiles.relativeFile(path)) return false;
        }
        return true;
    }

    private static DataObject info(PackBuild build) {
        return build.manifest().get("packinfo").orElseThrow().toJava(DataObject.class);
    }

    private static String text(DataObject info, String key, String fallback) {
        var raw = info.get(key).filter(v -> !v.current().isNull()).map(v -> v.toJava(Object.class)).orElse(null);
        return raw instanceof String value && !value.isBlank() ? value.strip() : fallback;
    }

    DataObject data() {
        return BuiltinCodecs.fromMap(DataObjectTypeRegister.shared(), Map.of(
                "key", key, "id", id, "uuid", uuid, "version", version,
                "name", name, "author", author, "selectable", selectable));
    }

    DataObject detail(PackBuild build) {
        var result = data();
        result.put("description", text(info(build), "description", ""));
        return result;
    }
}
