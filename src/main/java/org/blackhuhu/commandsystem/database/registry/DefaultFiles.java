package org.blackhuhu.commandsystem.database.registry;

import net.minecraft.server.packs.resources.ResourceManager;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.registry.DatabaseRegistry;
import org.blackhuhu.commandsystem.database.file.BuildReaderImpl;
import org.blackhuhu.commandsystem.database.file.CommandSystemFiles;
import org.blackhuhu.commandsystem.database.file.build;
import org.blackhuhu.commandsystem.register_list.FileModuleRegister;
import org.blackhuhu.commandsystem.subsystem.file_save.defaults.BuildResources;
import org.blackhuhu.commandsystem.subsystem.file_save.defaults.BuildWriter;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;

import java.nio.file.Path;
import java.util.LinkedHashSet;

/** 同一轮共享资源清单。遍历完整的声明快照，未实现默认文件入口的父子模块保持懒加载。 */
@ApiStatus.Internal
public final class DefaultFiles {
    private static final System.Logger LOG = System.getLogger(DefaultFiles.class.getName());

    private DefaultFiles() {}

    public static void prepare(DatabaseRegistry registry, Side side, Path configDirectory,
                               DataFileReader files, ResourceManager manager) {
        if (side == Side.COMMON) throw new IllegalArgumentException("默认文件需要具体逻辑端");
        if (!(registry instanceof DatabaseRegistryImpl runtime))
            throw new IllegalArgumentException("需要本端管理器的运行时注册表");
        var root = build.ROOT.resolve(configDirectory);
        var resources = new BuildResources(manager, side);
        try {
            // 先发布本端快照。子模块可以在自己的第一次回调中读取，不依赖扫描顺序。
            runtime.publish(side, new BuildReaderImpl.Sources(root, files, resources, resources.rootSection(side)));
            var entries = runtime.storages();
            var common = FileModuleRegister.path(CommandSystemFiles.KEY);
            // 先补齐公共目录。其他模块在第一次 get 时就可以按清单读取这些本地文件。
            var order = new LinkedHashSet<>(entries.keySet());
            if (entries.containsKey(common)) order.addFirst(common);
            for (var path : order) {
                var methods = entries.get(path).defaultFiles();
                if (methods.isEmpty()) continue;
                var reader = runtime.buildReader(runtime.changes(path));
                methods.forEach((method, entry) -> {
                    try (var writer = new BuildWriter(side, root, files, resources, path, reader)) {
                        entry.create(writer);
                    } catch (RuntimeException failure) {
                        LOG.log(System.Logger.Level.WARNING, "默认文件构建失败 " + side + " " + path + "." + method, failure);
                    }
                });
            }
        } finally {
            resources.finish();
        }
    }
}
