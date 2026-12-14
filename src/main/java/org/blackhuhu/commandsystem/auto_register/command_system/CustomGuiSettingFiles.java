package org.blackhuhu.commandsystem.auto_register.command_system;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.sub_system.command_system.CommandSystem;
import org.blackhuhu.commandsystem.api.sub_system.command_system.RegisterCommandSystemMethod;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.register_list.AutoRegistryHandler;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;
import org.blackhuhu.commandsystem.util.Side;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/** 控制包选择页的本地文件。由 command_system 校验路径、读取快照并管理文件监听。 */
@Version("1.0.0")
@RegisterCommandSystemMethod(key = CustomGuiSettingFiles.DIRECTORY, side = Side.CLIENT,
        folder = CustomGuiSettingFiles.DIRECTORY)
public final class CustomGuiSettingFiles implements Module {
    public static final String DIRECTORY = "custom_gui_setting";
    public static final String ENTRY = "main.html";
    private volatile DataObject empty;

    public static String directory() {
        return DatabasePaths.relative(AutoRegistryHandler.databaseDirectory(Side.CLIENT, CommandSystem.KEY, DIRECTORY),
                CommandSystem.KEY);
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

    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
    @Override public void saveOnRelease() {}
    @Override public boolean release(String key) { return false; }
}
