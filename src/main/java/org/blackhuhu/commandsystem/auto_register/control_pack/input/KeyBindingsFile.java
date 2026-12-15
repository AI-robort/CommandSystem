package org.blackhuhu.commandsystem.auto_register.control_pack.input;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.RegistrationPath;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.command_system.FileRegistration;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.register_list.AutoRegistryHandler;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.JsonData;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/** 正式选包的客户端文件。只解析有序 JSON，键名和手势由 GuiVM 在本地装配。 */
@Version("1.0.0")
@RegisterFileMethod(parent = ControlPack.KEY, key = "keybindings", side = Side.CLIENT)
public final class KeyBindingsFile implements Module {
    public static final class Layout implements FileRegistration {
        @Override public RegistrationPath directory(RegistrationPath parent) {
            return new RegistrationPath(parent, "drone_selector");
        }
    }

    @Bake(preload = false, persistent = false)
    @DataGetter(key = "keybindings.json", side = Side.CLIENT)
    private DataObject read(FileSource.Snapshot file) {
        try {
            String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(file.bytes())).toString();
            return JsonData.parse(json, AutoRegistryHandler.createDataObjects());
        } catch (IOException invalid) {
            throw new IllegalArgumentException("keybindings.json 解析失败 " + invalid.getMessage(), invalid);
        }
    }

    @Override public void init(DataObject initial) {}
    @Override public void saveOnRelease() {}
    @Override public boolean has(String key, Class<?> type, Class<?>... also) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... also) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
}
