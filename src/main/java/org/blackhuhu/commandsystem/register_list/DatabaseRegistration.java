package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.database.file.FileWebParser;
import org.blackhuhu.commandsystem.api.database.registry.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.AutoRegistry.MemberHandler;
import org.blackhuhu.commandsystem.util.MemberScan;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.blackhuhu.commandsystem.version.VersionManager.Entry;

import java.lang.annotation.Annotation;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;

/** 一轮 FML 扫描。先按端选版，再只解析胜出类的下属入口。跨存档保留未绑定的声明。 */
public final class DatabaseRegistration {
    private record Declarations(Map<List<String>, StorageDeclaration> storages,
                                Map<String, DatabaseRegistry.Handle> handles) {}
    private static volatile Map<Side, Declarations> published = Map.of();

    private static final class Candidates {
        final Map<String, Entry<String>> types = new LinkedHashMap<>();
        final Map<String, Entry<String>> webParsers = new LinkedHashMap<>();
        final VersionManager<String, String> parserVersions;
        final DataHandleRegister handles;
        final VersionManager<String, String> storageVersions;
        final Map<List<String>, StorageDeclaration> selected = new LinkedHashMap<>();

        Candidates(Side side) {
            storageVersions = new VersionManager<>(side.directory() + "/database/storage", types);
            parserVersions = new VersionManager<>(side.directory() + "/database/file_web", webParsers);
            handles = new DataHandleRegister(side);
        }
    }

    private final Candidates client = new Candidates(Side.CLIENT);
    private final Candidates server = new Candidates(Side.SERVER);
    private final MemberScan scan = new MemberScan();
    private int pending;

    void storage(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        String key = (String) data.annotationData().get("value");
        String owner = data.clazz().getClassName();
        var entry = new Entry<>(version, modId, owner, owner);
        for (var side : targets(data, dist)) side.storageVersions.register(key, entry);
    }

    void handle(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        for (var side : targets(data, dist)) side.handles.onScan(data, modId, version);
    }

    void webParser(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        String key = (String) data.annotationData().get("value");
        if (key == null || !key.matches("[a-zA-Z0-9_+-]+"))
            throw new IllegalArgumentException("文件网后缀必须是不带点的单个名称 " + key);
        String owner = data.clazz().getClassName();
        var entry = new Entry<>(version, modId, owner, owner);
        for (var side : targets(data, dist)) side.parserVersions.register(key.toLowerCase(Locale.ROOT), entry);
    }

    private List<Candidates> targets(ModFileScanData.AnnotationData data, Dist dist) {
        var side = data.annotationData().get("side") instanceof ModAnnotation.EnumHolder spec
                ? Side.valueOf(spec.value()) : Side.COMMON;
        return switch (side) {
            case SERVER -> List.of(server);
            case CLIENT -> dist == Dist.CLIENT ? List.of(client) : List.of();
            case COMMON -> dist == Dist.CLIENT ? List.of(client, server) : List.of(server);
        };
    }

    Map<Class<? extends Annotation>, MemberHandler> storageMembers() {
        return members(false);
    }

    Map<Class<? extends Annotation>, MemberHandler> fileMembers() {
        return members(true);
    }

    private Map<Class<? extends Annotation>, MemberHandler> members(boolean files) {
        var handlers = new LinkedHashMap<Class<? extends Annotation>, MemberHandler>();
        for (var type : StorageDeclaration.ANNOTATIONS) {
            handlers.put(type, (annotation, dist) -> {
                collect(server, Side.SERVER, files, annotation);
                if (dist == Dist.CLIENT) collect(client, Side.CLIENT, files, annotation);
                // AutoRegistry 对每个映射项回调一次，顺序不固定。任一项失败都不发布半张表。
                if (--pending == 0) publish(dist);
            });
        }
        pending += handlers.size();
        return handlers;
    }

    private void collect(Candidates side, Side logical, boolean files, Class<? extends Annotation> annotation) {
        if (files) {
            FileModuleRegister.forEachSelected(logical, (key, type) ->
                    side.selected.computeIfAbsent(FileModuleRegister.path(key), path -> new StorageDeclaration(type, logical))
                            .collect(scan, annotation));
        } else {
            side.types.forEach((key, entry) -> side.selected.computeIfAbsent(List.of(key), path -> {
                Class<?> type = load(entry.member());
                if (!DataStorage.class.isAssignableFrom(type))
                    throw new IllegalArgumentException("数据库存储必须实现 DataStorage " + entry.member());
                return new StorageDeclaration(type.asSubclass(DataStorage.class), logical);
            }).collect(scan, annotation));
            side.webParsers.forEach((suffix, entry) -> side.selected.computeIfAbsent(
                    List.of(FileWebParser.ROOT, suffix),
                    path -> new StorageDeclaration(load(entry.member()).asSubclass(FileWebParser.class), logical))
                    .collect(scan, annotation));
        }
    }

    private void publish(Dist dist) {
        var ready = new EnumMap<Side, Declarations>(Side.class);
        ready.put(Side.SERVER, declarations(server));
        if (dist == Dist.CLIENT) ready.put(Side.CLIENT, declarations(client));
        published = Map.copyOf(ready);
    }

    private Declarations declarations(Candidates source) {
        return new Declarations(Collections.unmodifiableMap(source.selected), source.handles.resolve(scan));
    }

    /** 与后端注册相同，只交付本端选中的声明。运行时自行创建懒加载句柄。 */
    public static void install(Side side, BiConsumer<List<String>, StorageDeclaration> storage,
                               BiConsumer<String, DatabaseRegistry.Handle> handle) {
        if (side == Side.COMMON) throw new IllegalArgumentException("数据库需要具体的逻辑端");
        var declarations = published.get(side);
        if (declarations == null) throw new IllegalStateException(side + " 数据库声明尚未就绪");
        declarations.storages().forEach(storage);
        declarations.handles().forEach(handle);
    }

    static Class<?> load(String name) {
        try {
            return Class.forName(name, false, Thread.currentThread().getContextClassLoader());
        } catch (ClassNotFoundException failure) {
            throw new IllegalArgumentException("找不到数据库注册类 " + name, failure);
        }
    }
}
