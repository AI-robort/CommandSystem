package org.blackhuhu.commandsystem.subsystem.control_pack;

import net.minecraft.resources.ResourceLocation;
import org.blackhuhu.commandsystem.api.subsystem.file_save.ConfigWriter;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.subsystem.file_save.RootFiles;

import java.util.HashSet;

/** 控制包决定哪些清单需要本地副本，目录和文件均由 build 创建。 */
final class PackDefaults {
    private static final System.Logger LOG = System.getLogger(PackDefaults.class.getName());

    private PackDefaults() {}

    static void prepare(ConfigWriter writer) {
        var handled = new HashSet<String>();
        writer.manifests(ControlPack.KEY).forEach((id, data) -> {
            try {
                PackBuild.identity(data);
                String name = folder(id);
                if (!handled.add(name)) throw new IllegalArgumentException("同名副本 " + name);
                if (copyToLocal(data)) writer.build("custom/" + name, id);
            } catch (IllegalArgumentException | IllegalStateException error) {
                LOG.log(System.Logger.Level.WARNING, "跳过控制包副本 " + id + "，" + error.getMessage());
            }
        });
        // 手工放入的包也可使用 copy。已关闭复制的资源包不能由这次遍历再次补写。
        for (String name : writer.localFolders("custom"))
            if (!handled.contains(name)) writer.build("custom/" + name, null);
    }

    static String folder(ResourceLocation id) {
        String path = id.getPath();
        int start = ControlPack.KEY.length() + 1;
        if (path.lastIndexOf('/') <= start) throw new IllegalArgumentException("控制包缺少独立目录 " + id);
        String name = path.substring(start, path.lastIndexOf('/'));
        if (!RootFiles.relativeFile(name)) throw new IllegalArgumentException("控制包缺少独立目录 " + id);
        return id.getNamespace() + "_" + name.replace('/', '+');
    }

    private static boolean copyToLocal(DataObject data) {
        var field = data.get("copyToLocal");
        if (field.isEmpty()) return true;
        if (!field.get().current().isNull() && field.get().toJava(Object.class) instanceof Boolean value) return value;
        throw new IllegalArgumentException("copyToLocal 必须是布尔值");
    }
}
