package org.blackhuhu.commandsystem.database.registry;

import net.minecraft.server.packs.resources.ResourceManager;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.registry.DatabaseRegistry;
import org.blackhuhu.commandsystem.database.file.build;
import org.blackhuhu.commandsystem.subsystem.file_save.defaults.BuildResources;
import org.blackhuhu.commandsystem.subsystem.file_save.defaults.BuildWriter;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;

import java.nio.file.Path;

/** 同一轮共享资源清单。遍历完整的声明快照，未实现默认文件入口的父子模块保持懒加载。 */
@ApiStatus.Internal
public final class DefaultFiles {
    private static final System.Logger LOG = System.getLogger(DefaultFiles.class.getName());

    private DefaultFiles() {}

    public static void prepare(DatabaseRegistry registry, Side side, Path configDirectory,
                               DataFileReader files, ResourceManager manager) {
        if (side == Side.COMMON) throw new IllegalArgumentException("默认文件需要具体逻辑端");
        var root = build.ROOT.resolve(configDirectory);
        var resources = new BuildResources(manager);
        try {
            registry.storages().forEach((path, storage) -> storage.defaultFiles().forEach((method, entry) -> {
                try (var writer = new BuildWriter(side, root, files, resources, path)) {
                    entry.create(writer);
                } catch (RuntimeException failure) {
                    LOG.log(System.Logger.Level.WARNING, "默认文件构建失败 " + side + " " + path + "." + method, failure);
                }
            }));
        } finally {
            resources.finish();
        }
    }
}
