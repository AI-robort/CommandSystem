package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.cache.RegisterResourceCaches;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheRegistry.Receiver;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheRegistry.Sender;
import org.blackhuhu.commandsystem.subsystem.database.cache.ResourceCacheRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.blackhuhu.commandsystem.version.VersionManager.Entry;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.IOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.objectweb.asm.Opcodes.ACC_PUBLIC;
import static org.objectweb.asm.Opcodes.ACC_STATIC;

/** 组键和两端共同选版。方向从方法注解取得，扫描期间不加载注册类及其依赖。 */
public final class ResourceCacheMethodRegister implements AutoRegistry.VersionedRegistryHandler {
    private record Group(String key, Side from, Side to) {}
    private record Pair(Endpoint from, Endpoint to) {}
    private record Endpoint(String name, String descriptor, int access, Side side, boolean watchChanges) {
        void validate(Class<?> parameter) {
            if ((access & (ACC_PUBLIC | ACC_STATIC)) != (ACC_PUBLIC | ACC_STATIC)
                    || !descriptor.equals(Type.getMethodDescriptor(Type.VOID_TYPE, Type.getType(parameter)))) {
                throw new IllegalArgumentException("缓存登记方法须为 public static void " + name
                        + "(" + parameter.getSimpleName() + ")");
            }
        }
    }

    private final Map<Group, Entry<Pair>> entries = new LinkedHashMap<>();
    private final VersionManager<Group, Pair> versions = new VersionManager<>("database/cache", entries);

    @Override
    public void register(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        String key = (String) data.annotationData().get("key");
        if (key == null || key.isBlank()) throw new IllegalArgumentException("缓存注册组键不能为空");
        String owner = data.clazz().getClassName();
        Pair pair = inspect(owner);
        var group = new Group(key, pair.from().side(), pair.to().side());
        if (dist != Dist.CLIENT && group.from() == Side.CLIENT && group.to() == Side.CLIENT) return;
        versions.register(group, new Entry<>(version, modId, owner, pair));
    }

    /** 保持开放，宿主完成私有存储登记后统一冻结。 */
    public ResourceCacheRegistryImpl create(Side side, Path root, DataObjectCodec codec) {
        var registry = new ResourceCacheRegistryImpl(side, root, codec);
        try {
            entries.forEach((group, entry) -> {
                if (side == group.from() || side == group.to()) bind(registry, group, entry);
            });
            return registry;
        } catch (RuntimeException | Error failure) {
            registry.close();
            throw failure;
        }
    }

    private static Pair inspect(String owner) {
        String path = owner.replace('.', '/') + ".class";
        try (var stream = Thread.currentThread().getContextClassLoader().getResourceAsStream(path)) {
            if (stream == null) throw new IOException("找不到缓存注册类 " + path);
            var node = new ClassNode();
            new ClassReader(stream).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            Endpoint from = null, to = null;
            for (var method : node.methods) {
                if (method.visibleAnnotations == null) continue;
                for (var annotation : method.visibleAnnotations) {
                    if (annotation.desc.equals(Type.getDescriptor(RegisterResourceCaches.From.class))) {
                        if (from != null) throw new IllegalArgumentException("重复声明 @From");
                        from = endpoint(method, annotation);
                    } else if (annotation.desc.equals(Type.getDescriptor(RegisterResourceCaches.To.class))) {
                        if (to != null) throw new IllegalArgumentException("重复声明 @To");
                        to = endpoint(method, annotation);
                    }
                }
            }
            if (from == null || to == null) throw new IllegalArgumentException("须各声明一个 @From 和 @To");
            return new Pair(from, to);
        } catch (IOException | RuntimeException failure) {
            throw new IllegalArgumentException("读取缓存注册组失败 " + owner, failure);
        }
    }

    private static Endpoint endpoint(MethodNode method, AnnotationNode annotation) {
        Side side = null;
        boolean watchChanges = true;
        for (int i = 0; i < annotation.values.size(); i += 2) {
            var value = annotation.values.get(i + 1);
            switch ((String) annotation.values.get(i)) {
                case "value" -> side = Side.valueOf(((String[]) value)[1]);
                case "watchChanges" -> watchChanges = (boolean) value;
            }
        }
        if (side == null || side == Side.COMMON) throw new IllegalArgumentException("缓存方向必须指定逻辑端");
        return new Endpoint(method.name, method.desc, method.access, side, watchChanges);
    }

    private static void bind(ResourceCacheRegistryImpl registry, Group group, Entry<Pair> entry) {
        var pair = entry.declaration();
        try {
            pair.from().validate(Sender.class);
            pair.to().validate(Receiver.class);
            var owner = Class.forName(entry.member(), false, Thread.currentThread().getContextClassLoader());
            var lookup = MethodHandles.privateLookupIn(owner, MethodHandles.lookup());
            if (registry.side() == group.from()) {
                var sender = registry.senderPort(group.to(), entry.provider(), entry.implementationVersion(), pair.from().watchChanges());
                lookup.findStatic(owner, pair.from().name(), MethodType.methodType(void.class, Sender.class)).invokeExact(sender);
            }
            if (registry.side() == group.to()) {
                var receiver = registry.receiverPort(group.from(), entry.provider(), entry.implementationVersion());
                lookup.findStatic(owner, pair.to().name(), MethodType.methodType(void.class, Receiver.class)).invokeExact(receiver);
            }
        } catch (Throwable failure) {
            if (failure instanceof Error error) throw error;
            throw new IllegalArgumentException("装配缓存注册组失败 " + group + " / " + entry.member(), failure);
        }
    }
}
