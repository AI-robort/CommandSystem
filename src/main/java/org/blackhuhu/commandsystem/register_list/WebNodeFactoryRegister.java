package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import net.neoforged.neoforge.common.util.Lazy;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.sub_system.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;
import org.blackhuhu.commandsystem.version.VersionManager;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/** 按逻辑端和文件后缀选择工厂。扫描阶段只处理注解，不加载其他端的工厂类。 */
public final class WebNodeFactoryRegister implements AutoRegistry.VersionedRegistryHandler {
    private static final class Declarations {
        final Map<String, VersionManager.Entry<Side>> entries = new LinkedHashMap<>();
        final VersionManager<String, Side> versions;

        Declarations(String path) {
            versions = new VersionManager<>(path, entries);
        }
    }

    private final Map<String, VersionManager.Entry<String>> metadata = new LinkedHashMap<>();
    private final VersionManager<String, String> readerVersions = new VersionManager<>("build/import", metadata);

    public Map<String, WebNodeFactory.ImportReader> readers() {
        var result = new LinkedHashMap<String, WebNodeFactory.ImportReader>();
        var loader = Thread.currentThread().getContextClassLoader();
        metadata.forEach((key, info) -> {
            if (info.declaration().isEmpty()) return;
            try {
                var type = Class.forName(info.declaration(), false, loader).asSubclass(WebNodeFactory.ImportReader.class);
                result.put(key, RegistrationFactory.factory(type).get());
            } catch (ReflectiveOperationException error) {
                throw new IllegalArgumentException("无法取得文件依赖提取器 " + key, error);
            }
        });
        return Map.copyOf(result);
    }

    private final Declarations client = new Declarations("client/file_web");
    private final Declarations server = new Declarations("server/file_web");

    @Override
    public void register(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        String key = normalize((String) data.annotationData().get("suffix"));
        var declared = (ModAnnotation.EnumHolder) data.annotationData().get("side");
        Side side = declared == null ? Side.COMMON : Side.valueOf(declared.value());
        var entry = new VersionManager.Entry<>(version, modId, data.clazz().getClassName(), side);
        var reader = (org.objectweb.asm.Type) data.annotationData().get("importReader");
        for (var part : java.util.List.of(Side.CLIENT, Side.SERVER)) {
            if (side != Side.COMMON && part != side) continue;
            readerVersions.register(part + "/" + key, new VersionManager.Entry<>(version, modId,
                    data.clazz().getClassName(), reader == null ? "" : reader.getClassName()));
        }
        if (side != Side.SERVER && dist == Dist.CLIENT) client.versions.register(key, entry);
        if (side != Side.CLIENT) server.versions.register(key, entry);
    }

    /** 每张文件网独立持有胜出工厂，首次按后缀查找时才构造。未登记的后缀返回 null。 */
    public Function<String, WebNodeFactory<?>> create(Side side) {
        if (Objects.requireNonNull(side) == Side.COMMON) throw new IllegalArgumentException("需要具体的运行端");
        var declarations = side == Side.CLIENT ? client : server;
        var factories = new LinkedHashMap<String, Lazy<WebNodeFactory<?>>>();
        var loader = Thread.currentThread().getContextClassLoader();
        declarations.entries.forEach((suffix, entry) -> {
            try {
                var type = Class.forName(entry.member(), false, loader).asSubclass(WebNodeFactory.class);
                var constructor = RegistrationFactory.factory(type);
                factories.put(suffix, Lazy.of(constructor::get));
            } catch (ClassNotFoundException | RuntimeException failure) {
                throw new IllegalArgumentException("装配文件节点工厂失败 " + suffix + " / " + entry.member(), failure);
            }
        });
        return suffix -> {
            var factory = factories.get(normalize(suffix));
            return factory == null ? null : factory.get();
        };
    }

    private static String normalize(String suffix) {
        if (suffix == null || suffix.isEmpty() || suffix.chars().anyMatch(c -> Character.isWhitespace(c)
                || Character.isSpaceChar(c) || c == '.' || c == '/' || c == '\\' || c == ':')) {
            throw new IllegalArgumentException("无效文件后缀 " + suffix);
        }
        return suffix.toLowerCase(Locale.ROOT);
    }
}
