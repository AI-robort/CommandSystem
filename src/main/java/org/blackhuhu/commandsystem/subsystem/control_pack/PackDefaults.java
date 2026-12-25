package org.blackhuhu.commandsystem.subsystem.control_pack;

import net.minecraft.resources.ResourceLocation;
import org.blackhuhu.commandsystem.api.subsystem.file_save.ConfigWriter;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.database.file.BuildReaderImpl;
import org.blackhuhu.commandsystem.database.file.build;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/** 在写入头有效期间完成资源发现和补缺。传给索引的只有清单快照和目录名。 */
record PackDefaults(List<PackBuild> bundled, List<String> folders) {
    private static final System.Logger LOG = System.getLogger(PackDefaults.class.getName());

    static PackDefaults prepare(ConfigWriter writer, BuildReaderImpl.Sources sources) {
        String directory = build.CONTROL_PACK.directory();
        var handled = new HashSet<String>();
        var candidates = new ArrayList<PackBuild>();
        writer.manifests(ControlPack.KEY).forEach((id, data) -> {
            try {
                var source = new ResourcePackSource(sources.resources(), sources.files(), id);
                String name = source.copyFolder();
                var candidate = PackBuild.parse(source, data);
                boolean copy = copyToLocal(data);
                candidates.add(candidate);
                if (!handled.add(name)) {
                    LOG.log(System.Logger.Level.WARNING, "副本目录重名，保留独立资源候选 " + id);
                } else if (copy) {
                    writer.build(directory + "/" + name, id);
                }
            } catch (RuntimeException error) {
                LOG.log(System.Logger.Level.WARNING, "跳过控制包清单 " + id + "，" + error.getMessage());
            }
        });
        // 包括手工安装的包和关闭复制之前已存在的副本。关闭复制不能令旧副本退出选版。
        var local = writer.localFolders(directory);
        for (String name : local)
            if (!handled.contains(name)) writer.build(directory + "/" + name, null);
        return new PackDefaults(List.copyOf(candidates), List.copyOf(local));
    }

    static String folder(ResourceLocation id) {
        String path = id.getPath();
        int start = ControlPack.KEY.length() + 1;
        if (!path.startsWith(ControlPack.KEY + "/") || path.lastIndexOf('/') <= start)
            throw new IllegalArgumentException("控制包缺少独立目录 " + id);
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
