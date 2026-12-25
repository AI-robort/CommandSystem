package org.blackhuhu.commandsystem.subsystem.control_pack;

import org.blackhuhu.commandsystem.api.subsystem.control_pack.PackSource;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.util.Side;

import java.util.UUID;

/** 通过身份校验的单个候选。版本只用于选版，清单和来源始终成对保留。 */
record PackBuild(String key, String version, PackSource source, DataObject manifest) {
    static PackBuild parse(PackSource source, DataObject manifest) {
        var info = object(manifest, "packinfo");
        if (info == null) throw new IllegalArgumentException("缺少 packinfo");
        String id = required(info, "id");
        if (id.indexOf('#') >= 0) throw new IllegalArgumentException("packinfo.id 不能包含 #");
        String raw = required(info, "uuid");
        var uuid = UUID.fromString(raw);
        if (!uuid.toString().equalsIgnoreCase(raw)) throw new IllegalArgumentException("uuid 格式错误");
        String version = required(info, "version");
        object(manifest, "client");
        object(manifest, "server");
        return new PackBuild(id + "#" + uuid, version, source, manifest);
    }

    private static DataObject object(DataObject from, String key) {
        var field = from.get(key);
        if (field.isEmpty()) return null;
        if (!field.get().current().isNull() && field.get().toJava(Object.class) instanceof DataObject value)
            return value;
        throw new IllegalArgumentException(key + " 必须是对象");
    }

    private static String required(DataObject data, String key) {
        var raw = data.get(key).filter(v -> !v.current().isNull()).map(v -> v.toJava(Object.class)).orElse(null);
        if (raw instanceof String text && !text.isBlank() && text.equals(text.strip()) && text.indexOf('\0') < 0)
            return text;
        throw new IllegalArgumentException("packinfo 缺少有效的 " + key);
    }

    DataObject section(Side side) { return object(manifest, side.directory()); }
}
