package org.blackhuhu.commandsystem.subsystem.database.file_source;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManager;
import net.neoforged.fml.ModList;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.transfer.ControlPackTransfer;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Function;

/** 每端一份资源管理器。账号缓存、文件身份与订阅仍由各自的 RootFiles 管理。 */
public final class GameResources {
    public static final String RESOURCE = "resource";
    public static final String BUILTIN = "builtin";
    public static final String PACKS = "controlpacks/";
    public static final String SHARED = PACKS + "shared/";
    public static final String PUBLIC = "control_pack/shared/";
    private volatile PackIndex packs;
    private Function<String, ControlPackTransfer> remote;
    public void remote(Function<String, ControlPackTransfer> source) {
        remote = source;
    }
    ControlPackTransfer remote(String key) {
        return remote == null || key == null ? null : remote.apply(key);
    }

    public void packs(PackIndex next) { packs = Objects.requireNonNull(next); }
    PackIndex packs() { return packs; }
    private final PackType type;
    private final Set<RootFiles> subscribers = Collections.newSetFromMap(new WeakHashMap<>());
    private volatile ResourceManager manager = ResourceManager.Empty.INSTANCE;

    public GameResources(boolean server) {
        type = server ? PackType.SERVER_DATA : PackType.CLIENT_RESOURCES;
    }

    synchronized void subscribe(RootFiles files) { subscribers.add(files); }

    public void reload(ResourceManager next) {
        List<RootFiles> roots;
        synchronized (this) {
            manager = Objects.requireNonNull(next);
            roots = List.copyOf(subscribers);
        }
        Set<DirtyMarkTransfer> marks = new HashSet<>();
        roots.forEach(root -> root.resourceChanged(marks));
        marks.forEach(DirtyMarkTransfer::markDirty);
    }

    public static boolean source(String key) {
        return RESOURCE.equals(key) || BUILTIN.equals(key);
    }

    /** 校验已经规范化的资源键。数据库直读同样不能使用点段、磁盘路径或省略命名空间。 */
    public static ResourceLocation location(String key) {
        int colon = key.indexOf(':');
        if (colon <= 0 || colon == key.length() - 1) throw new IllegalArgumentException("需要命名空间和资源路径 " + key);
        var id = ResourceLocation.tryBuild(key.substring(0, colon), key.substring(colon + 1));
        if (id == null || !safeSegment(id.getNamespace())) throw new IllegalArgumentException("资源标识无效 " + key);
        for (String part : id.getPath().split("/", -1)) {
            if (!safeSegment(part)) throw new SecurityException("非法资源路径 " + key);
        }
        return id;
    }

    private static boolean safeSegment(String name) {
        return !name.isEmpty() && !name.equals(".") && !name.equals("..") && !name.endsWith(".");
    }

    static ResourceLocation pack(String selection) {
        if (selection == null) return null;
        int split = selection.indexOf(':');
        if (split < 0 || !source(selection.substring(0, split))) return null;
        try {
            var id = location(selection.substring(split + 1));
            if (id.getPath().contains("/") || id.getPath().equals("shared")) return null;
            return id;
        } catch (IllegalArgumentException | SecurityException ignored) {
            return null;
        }
    }

    /** 只能访问该模组自己的 assets 或 data 子树，禁止通过资源路径读取类、配置等其他内容。 */
    private Path original(String namespace) throws IOException {
        var file = ModList.get().getModFileById(namespace);
        if (file == null) throw new FileNotFoundException("未安装模组 " + namespace);
        return file.getFile().findResource(type.getDirectory(), namespace);
    }

    final class Mount {
        private final boolean fixed;
        private final ResourceLocation selected;
        private final String prefix;
        private final String serverPack;

        Mount(String key) {
            serverPack = key;
            fixed = false;
            selected = null;
            prefix = "";
        }

        Mount(boolean fixed, ResourceLocation selected) {
            serverPack = null;
            this.fixed = fixed;
            this.selected = selected;
            this.prefix = selected == null ? "" : PACKS + selected.getPath() + "/";
        }

        String resolve(String path) {
            if (serverPack != null) {
                PackIndex.validate(path);
                return path;
            }
            if (selected != null) return location(selected.getNamespace() + ":" + prefix + path).toString();
            var id = location(path);
            if (!publicPath(id.getPath())) throw new SecurityException("控制包私有资源只能经选包后的 controlPack: 读取");
            return id.toString();
        }

        private boolean publicPath(String name) {
            if (name.startsWith("control_pack/")) return name.startsWith(PUBLIC);
            return !name.startsWith(PACKS) || name.startsWith(SHARED);
        }

        String cacheKey(String canonical) {
            if (serverPack != null) return serverPack + "/server/" + canonical;
            return (fixed ? BUILTIN : RESOURCE) + ":" + canonical;
        }

        InputStream open(String canonical) throws IOException {
            if (serverPack != null) return new java.io.ByteArrayInputStream(packs.read(serverPack, "server", canonical));
            var id = location(canonical);
            if (!fixed) return manager.open(id);
            Path base = original(id.getNamespace());
            Path file = base.resolve(id.getPath()).normalize();
            if (!file.startsWith(base) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                throw new FileNotFoundException(canonical);
            return Files.newInputStream(file);
        }

        List<String> keys() throws IOException {
            if (serverPack != null) return packs.files(serverPack, "server");
            var keys = new TreeSet<String>();
            if (fixed) {
                var namespaces = selected == null ? ModList.get().getMods().stream().map(mod -> mod.getModId()).toList()
                        : List.of(selected.getNamespace());
                for (String namespace : namespaces) {
                    Path base = original(namespace).resolve(prefix);
                    if (!Files.isDirectory(base)) continue;
                    try (var paths = Files.walk(base)) {
                        paths.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)).forEach(p -> {
                            String name = base.relativize(p).toString().replace('\\', '/');
                            if (ResourceLocation.isValidPath(name) && (selected != null || publicPath(name)))
                                keys.add(selected == null ? namespace + ":" + name : name);
                        });
                    }
                }
            } else {
                var resources = manager.listResources(selected == null ? "" : PACKS + selected.getPath(),
                        id -> selected == null ? publicPath(id.getPath()) : id.getNamespace().equals(selected.getNamespace())
                                && id.getPath().startsWith(prefix));
                for (var id : resources.keySet()) keys.add(selected == null ? id.toString() : id.getPath().substring(prefix.length()));
            }
            return List.copyOf(keys);
        }
    }
}
