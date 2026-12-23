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
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/** 扫描时按端和模块键选版。文件注册与数据库下属方法使用同一批胜出的类型。 */
public final class FileModuleRegister {
    public static final String ROOT = "root_file";
    private static final FileModuleRegister CLIENT = new FileModuleRegister(Side.CLIENT);
    private static final FileModuleRegister SERVER = new FileModuleRegister(Side.SERVER);

    private final Map<String, Entry<Side>> modules = new LinkedHashMap<>();
    private final VersionManager<String, Side> versions;

    private FileModuleRegister(Side side) {
        versions = new VersionManager<>(side.directory() + "/file/module", modules);
    }

    /** 自动登记和手动登记共用同一条分段路径，不与含斜杠的顶层键混淆。 */
    public static List<String> path(String key) {
        if (key.isBlank() || !key.equals(key.strip()) || key.indexOf('\0') >= 0 || key.contains("/")
                || key.contains("\\") || key.contains(":") || key.equals(".") || key.equals(".."))
            throw new IllegalArgumentException("无效的文件模块键 " + key);
        return List.of(ROOT, key);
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
        forEachSelected(side, registry::register);
    }

    static void forEachSelected(Side side, BiConsumer<String, Class<? extends FileModule>> register) {
        if (side != Side.CLIENT && side != Side.SERVER) throw new IllegalArgumentException("文件模块需要具体的逻辑端");
        var selected = side == Side.CLIENT ? CLIENT : SERVER;
        var loader = Thread.currentThread().getContextClassLoader();
        selected.modules.forEach((key, entry) -> {
            try {
                var type = Class.forName(entry.member(), false, loader).asSubclass(FileModule.class);
                register.accept(key, type);
            } catch (ClassNotFoundException e) {
                throw new IllegalArgumentException("找不到文件模块类 " + entry.member(), e);
            }
        });
    }
}
