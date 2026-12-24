package org.blackhuhu.commandsystem.database.file;

import org.blackhuhu.commandsystem.api.subsystem.file_save.RegisterFileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.file_save.defaults.BuildFiles;
import org.blackhuhu.commandsystem.util.Side;

import java.io.File;
import java.util.Optional;
import java.util.concurrent.CompletionStage;

/** 本地界面目录。默认文件由根清单统一补缺，读取沿用 command_system 的权限和监听。 */
@Version("1.0")
@RegisterFileModule(value = GuiSettingFiles.KEY, side = Side.CLIENT)
public final class GuiSettingFiles implements FileModule {
    static final String KEY = "custom_gui_setting";
    private BuildReaderImpl builds;

    @Override public void init(DataObject shared) {
        builds = shared.get(BUILD_READER).orElseThrow().toJava(BuildReaderImpl.class);
    }

    @Override public Optional<File> resolve(String request) {
        if (!BuildFiles.relativeFile(request)) return Optional.empty();
        return Optional.of(new File(build.GUI_SETTING.directory(), request));
    }

    CompletionStage<DataObject> read(String request, DirtyMarkTransfer dirty) {
        return CommandSystemFiles.readFile(builds, resolve(request), dirty);
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank() || !type.isInterface()) throw new IllegalArgumentException("需要有效的键和接口");
        for (var contract : required)
            if (!contract.isInterface()) throw new IllegalArgumentException("需要接口类型");
        return false;
    }
}
