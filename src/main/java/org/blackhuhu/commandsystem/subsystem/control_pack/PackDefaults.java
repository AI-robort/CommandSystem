package org.blackhuhu.commandsystem.subsystem.control_pack;

import net.minecraft.resources.ResourceLocation;
import org.blackhuhu.commandsystem.api.subsystem.file_save.Config;
import org.blackhuhu.commandsystem.api.subsystem.file_save.ConfigWriter;
import org.blackhuhu.commandsystem.api.subsystem.file_save.RegisterFileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.file.build;

import java.io.File;
import java.util.HashSet;
import java.util.Optional;
import java.util.UUID;

/** 只准备控制包副本，不依赖玩家选包、账号表和读取句柄。 */
@Version("1.0")
@RegisterFileModule(PackDefaults.KEY)
public final class PackDefaults implements FileModule, Config {
    public static final String KEY = "control_pack";
    private static final System.Logger LOG = System.getLogger(PackDefaults.class.getName());

    @Override public Optional<File> resolve(String request) { return Optional.empty(); }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank() || !type.isInterface()) throw new IllegalArgumentException("需要有效的键和接口");
        for (var contract : required)
            if (!contract.isInterface()) throw new IllegalArgumentException("需要接口类型");
        return false;
    }

    @Override public void create(ConfigWriter writer) {
        prepare(writer);
    }

    static void prepare(ConfigWriter writer) {
        String directory = build.CONTROL_PACK.directory();
        var handled = new HashSet<String>();
        writer.manifests(KEY).forEach((id, data) -> {
            try {
                String name = folder(id);
                if (!handled.add(name)) throw new IllegalArgumentException("同名副本 " + name);
                checkIdentity(data);
                if (copyToLocal(data)) writer.build(directory + "/" + name, id);
            } catch (RuntimeException error) {
                LOG.log(System.Logger.Level.WARNING, "跳过控制包副本 " + id + "，" + error.getMessage());
            }
        });
        // 手工放入的包也可使用 copy。已关闭复制的资源包不能由这次遍历再次补写。
        for (String name : writer.localFolders(directory))
            if (!handled.contains(name)) writer.build(directory + "/" + name, null);
    }

    private static void checkIdentity(DataObject data) {
        var info = data.get("packinfo").orElseThrow(() -> new IllegalArgumentException("缺少 packinfo"))
                .toJava(DataObject.class);
        text(info, "id");
        text(info, "version");
        String uuid = text(info, "uuid");
        if (!UUID.fromString(uuid).toString().equalsIgnoreCase(uuid))
            throw new IllegalArgumentException("uuid 格式错误");
    }

    private static String text(DataObject info, String key) {
        Object value = info.get(key).filter(v -> !v.current().isNull()).map(v -> v.toJava(Object.class)).orElse(null);
        if (value instanceof String s && !s.isBlank()) return s;
        throw new IllegalArgumentException("packinfo 缺少 " + key);
    }

    static String folder(ResourceLocation id) {
        String path = id.getPath();
        int start = KEY.length() + 1;
        if (path.lastIndexOf('/') <= start) throw new IllegalArgumentException("控制包缺少独立目录 " + id);
        String name = path.substring(start, path.lastIndexOf('/'));
        for (String part : name.split("/", -1))
            if (part.isBlank() || part.equals(".") || part.equals(".."))
                throw new IllegalArgumentException("控制包缺少独立目录 " + id);
        return id.getNamespace() + "_" + name.replace('/', '+');
    }

    private static boolean copyToLocal(DataObject data) {
        var field = data.get("copyToLocal");
        if (field.isEmpty()) return true;
        if (!field.get().current().isNull() && field.get().toJava(Object.class) instanceof Boolean value) return value;
        throw new IllegalArgumentException("copyToLocal 必须是布尔值");
    }
}
