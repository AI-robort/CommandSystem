package org.blackhuhu.commandsystem.auto_register.custom_gui_setting;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.RegistrationPath;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.database.command_system.FileRegistration;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.register_list.AutoRegistryHandler;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;
import org.blackhuhu.commandsystem.subsystem.database.file_source.FileDatabase;
import org.blackhuhu.commandsystem.util.Side;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

/** 选包入口和同一目录树中的资源共用一个文件来源。 */
@Version("1.0.0")
@RegisterFileMethod(parent = CommandSystemFiles.KEY, key = CustomGuiSettingFiles.KEY, side = Side.CLIENT)
public final class CustomGuiSettingFiles extends FileDatabase {
    public static final class Layout implements FileRegistration {
        @Override public RegistrationPath directory(RegistrationPath parent) {
            return new RegistrationPath(parent, CustomGuiSettingFiles.DIRECTORY);
        }
    }

    public static final String KEY = "CustomGuiSetting";
    public static final String DIRECTORY = "custom_gui_setting";
    public static final String ENTRY = "main.html";
    private volatile DataObject empty;

    public static Path directory() {
        return DatabasePaths.configDirectory(AutoRegistryHandler.databaseDirectory(Side.CLIENT, KEY, ""));
    }

    @Override public void init(DataObject data) { empty = data; }

    /** 同时覆盖根目录和任意层级的子目录。UTF-8 文件返回 body，其他文件保留原始字节。 */
    @Bake(preload = false, persistent = false)
    @DataGetter(key = "**/<file>", side = Side.CLIENT)
    private DataObject read(FileSource.Snapshot file) {
        byte[] bytes = file.bytes();
        try {
            var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes));
            return empty.with("body", text.toString());
        } catch (CharacterCodingException binary) {
            return empty.with("bytes", bytes);
        }
    }
}
