package org.blackhuhu.commandsystem.database.file;

import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataBridge;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.subsystem.file_save.Config;
import org.blackhuhu.commandsystem.api.subsystem.file_save.ConfigWriter;
import org.blackhuhu.commandsystem.api.subsystem.file_save.RegisterFileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.register_list.FileModuleRegister;
import org.blackhuhu.commandsystem.subsystem.file_save.defaults.BuildFiles;

import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** 公共目录的本端入口。资源根清单不参与物理文件定位。 */
@Version("1.0")
@RegisterFileModule(CommandSystemFiles.KEY)
public final class CommandSystemFiles implements FileModule, Config {
    public static final String KEY = "command_system";
    private BuildReaderImpl builds;

    @Override public void init(DataObject shared) {
        builds = shared.get(BUILD_READER).orElseThrow().toJava(BuildReaderImpl.class);
    }

    @Override public void create(ConfigWriter writer) {
        writer.build("", DefaultBuild.RESOURCE);
    }

    @Override public Optional<File> resolve(String request) {
        return BuildFiles.publicFile(request) ? Optional.of(new File(request)) : Optional.empty();
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank() || !type.isInterface()) throw new IllegalArgumentException("需要有效的键和接口");
        for (var contract : required)
            if (!contract.isInterface()) throw new IllegalArgumentException("需要接口类型");
        return false;
    }

    @RegisterDataBridge
    private CompletionStage<DataObject> read(DataTable table, DataObject data, DirtyMarkTransfer dirty) {
        return readFile(builds, resolve(request(data)), dirty);
    }

    static CompletionStage<DataObject> readFile(BuildReaderImpl builds, Optional<File> resolved, DirtyMarkTransfer dirty) {
        var sources = builds.sources();
        if (sources == null) return IssuedHandle.failure("BUILD_UNAVAILABLE");
        if (resolved.isEmpty()) return IssuedHandle.failure("INVALID_PATH");
        String name = resolved.get().getPath().replace('\\', '/');
        return CompletableFuture.supplyAsync(() -> {
            try {
                var file = BuildFiles.checkedFile(sources.root(), name);
                return sources.files().reader(file, dirty);
            } catch (IOException | IllegalArgumentException | SecurityException invalid) {
                return IssuedHandle.error("INVALID_PATH");
            }
        });
    }

    static String request(DataObject data) {
        if (data == null) return null;
        var field = data.get("request").filter(value -> !value.current().isNull());
        return field.isPresent() && field.get().toJava(Object.class) instanceof String path ? path : null;
    }

    @Version("1.0")
    @RegisterDataHandle(value = KEY, localOnly = true)
    public static final class Handle {
        public static DataHandle getHandle(DataTable table, DataObject input) {
            String path = request(input);
            if ("build.json".equals(path)) return DefaultBuild.manifestHandle(table);
            if (!BuildFiles.publicFile(path)) return table.handle(Map.of());
            var root = table.bridges(FileModuleRegister.ROOT, DataStorage.class);
            if (path.startsWith(GuiSettingFiles.KEY + "/") && table.fileRegistry().has(GuiSettingFiles.KEY)) {
                String relative = path.substring(GuiSettingFiles.KEY.length() + 1);
                var directory = root.child(GuiSettingFiles.KEY, GuiSettingFiles.class);
                return table.handle(Map.of("read", directory.watch((files, view, mark) ->
                        files.read(relative, mark), () -> true)));
            }
            var module = root.child(KEY, CommandSystemFiles.class);
            return table.handle(Map.of("read", module.watch((files, view, mark) ->
                    files.read(view, input, mark), () -> true)));
        }
    }
}
