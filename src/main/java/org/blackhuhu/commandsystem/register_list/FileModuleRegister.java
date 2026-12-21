package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileRegistry;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.blackhuhu.commandsystem.version.VersionManager.Entry;

import java.util.LinkedHashMap;
import java.util.Map;

/** 扫描时按端和模块键选版。装配时只加载本端胜出的类型，实例由账号表按需创建。 */
public final class FileModuleRegister {
    private static final FileModuleRegister CLIENT = new FileModuleRegister(Side.CLIENT);
    private static final FileModuleRegister SERVER = new FileModuleRegister(Side.SERVER);

    private final Map<String, Entry<Side>> modules = new LinkedHashMap<>();
    private final VersionManager<String, Side> versions;

    private FileModuleRegister(Side side) {
        versions = new VersionManager<>(side.directory() + "/file/module", modules);
    }

    static void onScan(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        var spec = data.annotationData();
        var key = (String) spec.get("value");
        var side = spec.get("side") instanceof ModAnnotation.EnumHolder value
                ? Side.valueOf(value.value()) : Side.COMMON;
        var entry = new Entry<>(version, modId, data.clazz().getClassName(), side);
        if (side != Side.CLIENT) SERVER.versions.register(key, entry);
        if (dist == Dist.CLIENT && side != Side.SERVER) CLIENT.versions.register(key, entry);
    }

    public static void install(Side side, FileRegistry registry) {
        if (side != Side.CLIENT && side != Side.SERVER) throw new IllegalArgumentException("文件模块需要具体的逻辑端");
        var selected = side == Side.CLIENT ? CLIENT : SERVER;
        var loader = Thread.currentThread().getContextClassLoader();
        selected.modules.forEach((key, entry) -> {
            try {
                var type = Class.forName(entry.member(), false, loader).asSubclass(FileModule.class);
                registry.register(key, type);
            } catch (ClassNotFoundException e) {
                throw new IllegalArgumentException("找不到文件模块类 " + entry.member(), e);
            }
        });
    }
}
