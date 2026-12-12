package org.blackhuhu.commandsystem.subsystem.database.command_system;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache.Key;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemDataRegistry;
import org.blackhuhu.commandsystem.api.database.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.subsystem.database.cache.ResourceCacheRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.cache.ResourceCacheRegistryImpl.Receiving;
import org.blackhuhu.commandsystem.subsystem.database.control_pack.ControlPackRegistryImpl;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/** 本端统一读取声明。每组只取得自己的临时登记口，全部校验成功后一次发布。 */
public final class CommandSystemDataRegistryImpl {
    /** 纯文件的 type、fixed、reader 为空。缓存声明中 fixed 为空表示由调用方提供实例标识。 */
    public record Route(String path, Key fixed, String type, Receiving<?> reader) {}

    private final Map<String, Group> groups = new LinkedHashMap<>();
    private volatile Map<String, Route> routes;

    public void register(String group, CommandSystemDataRegistry.Registration registration) {
        if (routes != null) throw new IllegalStateException("数据注册表已冻结");
        check(group);
        if (groups.containsKey(group)) throw new IllegalArgumentException("重复的数据注册组 " + group);
        var port = new Group();
        try {
            registration.register(port);
        } finally {
            port.owner = null;
        }
        groups.put(group, port);
    }

    public void freeze(ControlPackRegistryImpl packs, ResourceCacheRegistryImpl cache,
                       Function<String, WebNodeFactory<?>> factories) {
        if (routes != null) return;
        if (packs.side() != cache.side()) throw new IllegalArgumentException("数据源的逻辑端不一致");
        if (!cache.active()) throw new IllegalStateException("缓存注册表尚未就绪");
        var reserved = packs.methods().keySet();
        var result = new LinkedHashMap<String, Route>();
        groups.forEach((group, port) -> port.entries.forEach((key, binding) -> {
            if (reserved.contains(key) || result.containsKey(key)) {
                throw new IllegalArgumentException("数据键冲突 " + group + " / " + key);
            }
            result.put(key, binding.resolve(cache, factories));
        }));
        routes = Map.copyOf(result);
        groups.clear();
    }

    /** 只查询外部声明。控制包业务键由调用方在当前绑定下交给控制包注册表。 */
    public Route route(String key) {
        var snapshot = routes;
        if (snapshot == null) throw new IllegalStateException("数据注册表尚未冻结");
        return snapshot.get(key);
    }

    private static void check(String text) {
        if (text == null || text.isBlank()) throw new IllegalArgumentException("数据登记标识不能为空");
    }

    private static final class Group implements CommandSystemDataRegistry {
        final Map<String, Binding> entries = new LinkedHashMap<>();
        Thread owner = Thread.currentThread();

        private void checkKey(String key) {
            if (owner != Thread.currentThread()) throw new IllegalStateException("数据登记口只在当前注册回调中有效");
            check(key);
        }

        @Override public void registerFile(String key, String relativePath) {
            checkKey(key);
            checkPath(relativePath);
            var item = entries.computeIfAbsent(key, ignored -> new Binding());
            if (item.path != null || item.dynamic()) throw new IllegalArgumentException("文件登记冲突 " + key);
            item.path = relativePath;
        }

        @Override public void registerCache(String key, Key source) {
            checkKey(key);
            check(source.type());
            check(source.id());
            var item = entries.computeIfAbsent(key, ignored -> new Binding());
            if (item.type != null) throw new IllegalArgumentException("缓存登记冲突 " + key);
            item.type = source.type();
            item.fixed = source;
        }

        @Override public void registerCacheType(String key, String type) {
            checkKey(key);
            check(type);
            var item = entries.computeIfAbsent(key, ignored -> new Binding());
            if (item.path != null || item.type != null) throw new IllegalArgumentException("多实例缓存登记冲突 " + key);
            item.type = type;
        }
    }

    /** 只检查静态声明。真实文件和链接在文件网每次打开时另行校验。 */
    private static void checkPath(String path) {
        if (!CommandSystemFiles.relative(path) || path.startsWith("@/") || Path.of(path).isAbsolute()) {
            throw new IllegalArgumentException("需要配置根下的相对文件名 " + path);
        }
        var parts = path.toLowerCase(Locale.ROOT).split("/", -1);
        if (parts[0].equals("cache") || parts[0].equals("builtin") || parts[0].equals("custom")) {
            throw new IllegalArgumentException("不能登记内部目录 " + path);
        }
        for (String part : parts) {
            if (part.endsWith(".") || part.endsWith(" ") || part.endsWith(".zip")) {
                throw new IllegalArgumentException("数据文件路径无效 " + path);
            }
        }
    }

    private static final class Binding {
        String path;
        Key fixed;
        String type;

        boolean dynamic() { return type != null && fixed == null; }

        Route resolve(ResourceCacheRegistryImpl cache, Function<String, WebNodeFactory<?>> factories) {
            if (path != null) {
                int dot = path.lastIndexOf('.');
                var factory = dot <= path.lastIndexOf('/') ? null : factories.apply(path.substring(dot + 1));
                if (factory == null || factory.type() != DataObject.class) {
                    throw new IllegalArgumentException("文件工厂须产出 DataObject " + path);
                }
            }
            var reader = type == null ? null : cache.receiver(type);
            if (type != null && reader == null) throw new IllegalArgumentException("未登记的公开缓存类型 " + type);
            if (path != null && reader != null && reader.from() != reader.to()) {
                throw new IllegalArgumentException("跨端缓存不能回退到本地文件 " + type);
            }
            return new Route(path, fixed, type, reader);
        }
    }
}
