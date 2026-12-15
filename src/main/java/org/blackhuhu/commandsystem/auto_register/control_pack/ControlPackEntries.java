package org.blackhuhu.commandsystem.auto_register.control_pack;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.RegistrationPath;
import org.blackhuhu.commandsystem.api.database.command_system.FileRegistration;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.register_list.AutoRegistryHandler;
import org.blackhuhu.commandsystem.util.Side;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

/** 两端的入口与普通下属方法走同一棵路径树。扫描只匹配模板，正文按需解码。 */
public abstract class ControlPackEntries implements Module {
    @Version("1.0.0")
    @RegisterFileMethod(parent = ControlPack.KEY, key = "dronePage",
            side = Side.CLIENT, required = true)
    public static final class DronePage extends ControlPackEntries {
        public static final class Layout implements FileRegistration {
            @Override public RegistrationPath directory(RegistrationPath parent) {
                return new RegistrationPath(parent, "drone_selector");
            }
        }

        @DataGetter(key = "pages/main.html", side = Side.CLIENT)
        private DataObject page(FileSource.Snapshot file) { return text(file); }
    }

    @Version("1.0.0")
    @RegisterFileMethod(parent = ControlPack.KEY, key = "rules", side = Side.SERVER, required = true)
    public static final class Rules extends ControlPackEntries {
        @DataGetter(key = "rules.lua", side = Side.SERVER)
        private DataObject rules(FileSource.Snapshot file) { return text(file); }
    }

    private static DataObject text(FileSource.Snapshot file) {
        try {
            var body = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(file.bytes()));
            return AutoRegistryHandler.createDataObjects().builder().put("body", body.toString()).build();
        } catch (CharacterCodingException bad) {
            throw new IllegalArgumentException("控制包入口必须使用 UTF-8", bad);
        }
    }

    @Override public void init(DataObject data) {}
    @Override public void saveOnRelease() {}
    @Override public boolean has(String key, Class<?> type, Class<?>... also) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... also) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
}
