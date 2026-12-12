package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModAnnotation;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackBaker;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackRegistry.MethodInfo;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackRegistry.RenderInfo;
import org.blackhuhu.commandsystem.api.database.control_pack.RegisterControlPackMethod;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker.Format;
import org.blackhuhu.commandsystem.api.database.control_pack.render.RegisterControlPackRender;
import org.blackhuhu.commandsystem.subsystem.database.control_pack.ControlPackRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.blackhuhu.commandsystem.version.VersionManager.Entry;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/** 扫描只保留各端的胜出声明。外观生成器按类型选版，读取器按完整格式选版。 */
public final class ControlPackMethodRegister implements AutoRegistry.VersionedRegistryHandler {
    private static final class Declarations<K, T> {
        final Map<K, Entry<T>> entries = new LinkedHashMap<>();
        final VersionManager<K, T> versions;

        Declarations(String path) {
            versions = new VersionManager<>(path, entries);
        }
    }

    private final Declarations<String, Side> client = new Declarations<>("client/control_pack/methods");
    private final Declarations<String, Side> server = new Declarations<>("server/control_pack/methods");
    private final Declarations<String, Format> bakers = new Declarations<>("server/control_pack/render");
    private final Declarations<Format, Format> readers = new Declarations<>("client/control_pack/render");

    @Override
    public void register(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        var fields = data.annotationData();
        var declared = (ModAnnotation.EnumHolder) fields.get("side");
        Side side = declared == null ? Side.COMMON : Side.valueOf(declared.value());
        if (side == Side.CLIENT && dist != Dist.CLIENT) return;
        String annotation = data.annotationType().getClassName();
        String member = data.clazz().getClassName();
        if (annotation.equals(RegisterControlPackMethod.class.getName())) {
            String key = (String) fields.get("key");
            var entry = new Entry<>(version, modId, member, side);
            if (side != Side.SERVER && dist == Dist.CLIENT) client.versions.register(key, entry);
            if (side != Side.CLIENT) server.versions.register(key, entry);
        } else if (annotation.equals(RegisterControlPackRender.class.getName())) {
            if (side == Side.COMMON) throw new IllegalArgumentException("外观登记必须指定 CLIENT 或 SERVER");
            String type = (String) fields.get("type");
            if (type == null || type.isBlank() || !(fields.get("formatVersion") instanceof Integer v) || v <= 0) {
                throw new IllegalArgumentException("无效的控制包外观格式 " + member);
            }
            var format = new Format(type, v);
            var entry = new Entry<>(version, modId, member, format);
            if (side == Side.SERVER) bakers.versions.register(type, entry);
            else readers.versions.register(format, entry);
        } else {
            throw new IllegalArgumentException("未知的控制包内容注册注解 " + annotation);
        }
    }

    /** 在本端装配时检查胜出类的类型和构造器，构造与文件访问留到首次任务。 */
    public ControlPackRegistryImpl create(Side side) {
        var registry = new ControlPackRegistryImpl(side);
        var methods = side == Side.SERVER ? server : client;
        methods.entries.forEach((key, entry) -> registry.registerMethod(
                new MethodInfo(key, entry.implementationVersion(), entry.provider()),
                factory(key, entry, ControlPackBaker.class)));
        if (side == Side.SERVER) {
            bakers.entries.forEach((type, entry) -> registry.registerRenderBaker(
                    info(entry), factory(type, entry, ControlPackRenderBaker.class)));
        } else {
            readers.entries.forEach((format, entry) -> {
                var reader = factory(format, entry, ControlPackRenderBaker.Reader.class);
                registry.registerRenderReader(info(entry), reader::get);
            });
        }
        registry.freeze();
        return registry;
    }

    private static RenderInfo info(Entry<Format> entry) {
        return new RenderInfo(entry.declaration(), entry.implementationVersion(), entry.provider());
    }

    private static <T> Supplier<? extends T> factory(Object key, Entry<?> entry, Class<T> contract) {
        try {
            var type = Class.forName(entry.member(), false, Thread.currentThread().getContextClassLoader());
            return RegistrationFactory.factory(type.asSubclass(contract));
        } catch (ClassNotFoundException | RuntimeException | LinkageError failure) {
            throw new IllegalArgumentException("装配控制包内容失败 " + key + " / " + entry.member(), failure);
        }
    }
}
