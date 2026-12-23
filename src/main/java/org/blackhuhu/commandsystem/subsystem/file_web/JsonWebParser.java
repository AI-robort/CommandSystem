package org.blackhuhu.commandsystem.subsystem.file_web;

import org.blackhuhu.commandsystem.api.database.file.FileWebParser;
import org.blackhuhu.commandsystem.api.subsystem.file_web.RegisterFileWebParser;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** 仅顶层 import 声明依赖。别名映射保留在原始 JSON 数据中。 */
@Version("1.0")
@RegisterFileWebParser("json")
public final class JsonWebParser implements FileWebParser {
    @Override public List<Import> parse(DataObject file) throws IOException {
        var field = file.get("import");
        if (field.isEmpty()) return List.of();
        Object value = field.get().toJava(Object.class);
        if (value instanceof String path) return List.of(new Import(path, ""));
        var paths = new ArrayList<Import>();
        if (value instanceof DataObject aliases) {
            for (var item : aliases.values().entrySet()) paths.add(new Import(path(item.getValue()), item.getKey()));
        } else if (value instanceof List<?> list) {
            for (var item : list) paths.add(new Import(path(item), ""));
        } else throw new IOException("JSON import 需要路径、列表或别名映射");
        return paths;
    }

    private static String path(Object value) throws IOException {
        if (value instanceof ValueContainer field && !field.current().isNull()
                && field.toJava(Object.class) instanceof String path) return path;
        throw new IOException("JSON 导入路径必须是字符串");
    }
}
