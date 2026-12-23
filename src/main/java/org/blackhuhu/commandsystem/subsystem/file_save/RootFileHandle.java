package org.blackhuhu.commandsystem.subsystem.file_save;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.database.file.AccountFileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

import java.util.Map;

/** 只绑定相对请求。文件模块和选包状态在桥调用时才由当前账号提供。 */
@Version("1.0")
@RegisterDataHandle(value = "root_file", localOnly = true)
public final class RootFileHandle {
    private RootFileHandle() {}

    public static DataHandle getHandle(DataTable table, DataObject data) {
        if (data == null) return table.handle(Map.of());
        var value = data.get("request").filter(field -> !field.current().isNull())
                .map(field -> field.toJava(Object.class)).orElse(null);
        if (!(value instanceof String path)) return table.handle(Map.of());
        String request = path.replace('\\', '/');
        if (!RootFiles.relative(request)) return table.handle(Map.of());

        int separator = request.indexOf('/');
        String first = separator < 0 ? request : request.substring(0, separator);
        var registry = FileRegistryImpl.of(table);
        var root = table.bridges(RootFileStorage.KEY, RootFileStorage.class);
        PermissionBridge read;
        if (registry.has(first)) {
            if (separator < 0) return table.handle(Map.of());
            String local = request.substring(separator + 1);
            if (local.contains(":")) return table.handle(Map.of());
            read = root.child(first, FileModule.class).watch((module, node, dirty) ->
                    registry.files().read(() -> module instanceof AccountFileModule scoped
                            ? scoped.resolve(node, local) : module.resolve(local), dirty), () -> true);
        } else {
            if (request.contains(":")) return table.handle(Map.of());
            // 后续如登记了同名模块，已签发的普通路径不能继续绕过它。
            read = root.watch((storage, node, dirty) -> storage.read(request, dirty), () -> !registry.has(first));
        }
        return table.handle(Map.of("read", read));
    }
}
