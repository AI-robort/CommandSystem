package org.blackhuhu.commandsystem.subsystem.control_pack;

import org.blackhuhu.commandsystem.api.subsystem.control_pack.PackSource;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.subsystem.file_save.RootFiles;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;

/** 扫描通过的清单。当前账号的选择和功能读取结果均不存放在清单内。 */
record PackBuild(String key, String version, PackSource source, DataObject build) {
    static PackBuild parse(PackSource source, DataObject build) {
        return new PackBuild(identity(build), text(object(build, "packinfo"), "version"), source, build);
    }

    static String identity(DataObject build) {
        var info = object(build, "packinfo");
        String id = text(info, "id");
        String uuid = text(info, "uuid");
        String version = text(info, "version");
        if (id == null || uuid == null || version == null)
            throw new IllegalArgumentException("packinfo 缺少 id、uuid 或 version");
        var identity = UUID.fromString(uuid);
        if (!identity.toString().equalsIgnoreCase(uuid)) throw new IllegalArgumentException("uuid 格式错误");
        return id + "#" + identity;
    }

    private static DataObject object(DataObject data, String key) {
        return data.get(key).map(v -> v.toJava(DataObject.class)).orElse(null);
    }

    static String text(DataObject data, String key) {
        if (data == null) return null;
        Object value = data.get(key).filter(v -> !v.current().isNull()).map(v -> v.toJava(Object.class)).orElse(null);
        return value instanceof String s && !s.isBlank() ? s : null;
    }

    DataObject read(Side side, String key, DirtyMarkTransfer dirty) {
        try {
            var section = object(build, side.directory());
            if (section == null || section.get(key).isEmpty()) return IssuedHandle.error("FEATURE_NOT_FOUND");
            String path = text(section, key);
            if (path == null || !RootFiles.relativeFile(path)) return IssuedHandle.error("INVALID_PATH");
            DataObject content = source.read(path, dirty);
            if (IssuedHandle.failed(content)) return content;
            return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of(
                    "path", source.address(path), "relativePath", path, "data", content,
                    "controlPackKey", this.key, "version", version));
        } catch (IllegalArgumentException | SecurityException invalid) {
            return IssuedHandle.error("INVALID_PATH");
        } catch (IOException failure) {
            return IssuedHandle.error("READ_FAILED");
        }
    }
}
