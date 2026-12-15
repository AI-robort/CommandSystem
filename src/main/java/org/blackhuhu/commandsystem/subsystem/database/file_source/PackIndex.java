package org.blackhuhu.commandsystem.subsystem.database.file_source;

import com.mojang.logging.LogUtils;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.DataPackConfig;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ControlPackCatalog.Source;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ServerControlPackCatalog.Eligibility;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ServerControlPackCatalog.Registration;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;
import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;
import org.blackhuhu.commandsystem.util.data_object.JsonData;
import org.slf4j.Logger;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import static org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ControlPackCatalog.*;

/** 服务端发布一整代只读清单。客户端只能取得公开条目，不能指定物理路径。 */
public final class PackIndex {
    private static final Logger LOG = LogUtils.getLogger();
    private static final int MAX_MANIFEST = 64 * 1024;
    private final Map<String, Pack> packs;
    private final DataObject catalog;
    private final List<Registration> registrations;
    private final Map<String, Eligibility> eligibility;
    private final ResourceManager resources;

    record Pack(String key, Source source, DataObject manifest, Path disk, String prefix, String namespace) {}

    record Bundled(Pack pack, byte[] bytes) {}

    private PackIndex(Map<String, Pack> packs, ResourceManager resources, DataObjectCodec codec,
                      List<Registration> declarations) {
        this.packs = Map.copyOf(packs);
        this.resources = resources;
        registrations = declarations.stream().map(r -> new Registration(
                r.key(), r.side(), r.required(), List.copyOf(r.templates()))).toList();
        var rules = new PackRules(registrations);
        var states = new HashMap<String, Eligibility>();
        for (String key : packs.keySet()) {
            try {
                states.put(key, rules.check(files(key, ControlPack.CLIENT_ROOT), files(key, ControlPack.SERVER_ROOT)));
            } catch (IOException | UncheckedIOException | SecurityException malformed) {
                LOG.warn("无法核对控制包入口，停用 {}", key, malformed);
            }
        }
        eligibility = Map.copyOf(states);
        // 只把玩家能看到的条目发往客户端，不传服务端注册模板、缺项信息或 AI 授权。
        catalog = DataObjectContents.readOnly(codec.builder().put("entries", packs.values().stream().filter(pack -> visible(pack.key)).map(pack ->
                codec.builder().put("key", pack.key).put("source", pack.source.name()).put("selectable", selectable(pack.key))
                        .put("manifest", pack.manifest).build()).toList()).build());
        codec.encode(catalog);
    }

    public DataObject catalog() { return catalog; }
    public List<Registration> registrations() { return registrations; }
    public Optional<Eligibility> eligibility(String key) {
        return key == null ? Optional.empty() : Optional.ofNullable(eligibility.get(key));
    }

    public boolean visible(String key) {
        return eligibility(key).filter(status -> status.hasClient() || !status.hasServer()).isPresent();
    }

    public boolean selectable(String key) {
        return eligibility(key).filter(Eligibility::playerSelectable).isPresent();
    }

    public boolean contains(String key) { return eligibility(key).isPresent(); }

    public static PackIndex scan(Path config, ResourceManager resources, DataObjectCodec codec,
                                 List<Registration> registrations) throws IOException {
        var found = new TreeMap<String, Pack>();
        Path custom = config.resolve(CUSTOM_ROOT);
        try {
            DatabasePaths.requireDirectory(config);
            DatabasePaths.requireDirectory(custom);
            try (var paths = Files.list(custom)) {
                for (Path path : paths.sorted().toList()) {
                    try { local(found, path, codec); }
                    catch (IOException | RuntimeException bad) { LOG.warn("跳过无效的自定义控制包 {}: {}", path, bad.getMessage()); }
                }
            }
        } catch (IOException | SecurityException bad) {
            LOG.warn("无法扫描自定义控制包 {}", custom, bad);
        }

        var bundled = bundled(resources, codec);
        for (var entry : bundled) found.put(entry.pack.key, entry.pack);
        var result = new PackIndex(found, resources, codec, registrations);
        refreshMirror(config, resources, bundled);
        LOG.info("服务端控制包清单 {}", found.keySet());
        return result;
    }

    /** 进标题页前只导出本机模组提供的公开文件。这里不扫描 custom，也不发布可选包清单。 */
    public static void exportBuiltins(Path config, PackRepository repository, DataObjectCodec codec) {
        repository.reload();
        repository.setSelected(DataPackConfig.DEFAULT.getEnabled());
        try (var data = new MultiPackResourceManager(PackType.SERVER_DATA, repository.openAllSelected())) {
            refreshMirror(config, data, bundled(data, codec));
        }
    }

    private static void refreshMirror(Path config, ResourceManager resources, List<Bundled> packs) {
        try {
            int refreshed = PackMirror.refresh(config, resources, packs);
            LOG.info("已刷新 {}/{} 个资源控制包的展示副本", refreshed, packs.size());
        } catch (IOException | RuntimeException bad) {
            LOG.warn("刷新内置包展示副本失败，仍使用数据包原件", bad);
        }
    }

    /** 标题页导出与服务端选包共用包根、命名空间和清单校验。 */
    private static List<Bundled> bundled(ResourceManager resources, DataObjectCodec codec) {
        var manifests = resources.listResources(RESOURCE_ROOT, id -> {
            String path = id.getPath();
            return path.startsWith(RESOURCE_ROOT + "/") && path.endsWith("/" + MANIFEST)
                    && path.lastIndexOf('/') == path.indexOf('/', RESOURCE_ROOT.length() + 1);
        });
        var result = new ArrayList<Bundled>();
        for (var entry : manifests.entrySet()) {
            var id = entry.getKey();
            String path = id.getPath();
            int last = path.lastIndexOf('/');
            String name = path.substring(RESOURCE_ROOT.length() + 1, last);
            String key = "resource:" + id.getNamespace() + ":" + name;
            if (GameResources.pack(key) == null || !FileSources.validPack(name)) continue;
            try (InputStream stream = entry.getValue().open()) {
                byte[] bytes = limited(stream, MAX_MANIFEST);
                var manifest = parse(bytes, codec);
                var pack = new Pack(key, Source.RESOURCE, manifest, null, path.substring(0, last + 1), id.getNamespace());
                result.add(new Bundled(pack, bytes));
            } catch (IOException | RuntimeException bad) {
                LOG.warn("跳过无效的资源控制包 {}: {}", id, bad.getMessage());
            }
        }
        return result;
    }

    private static void local(Map<String, Pack> found, Path path, DataObjectCodec codec) throws IOException {
        String name = path.getFileName().toString();
        var attributes = FileSources.localAttributes(path);
        if (!FileSources.validPack(name) || !path.equals(path.toRealPath())) return;
        if (attributes.isDirectory()) {
            Path manifest = path.resolve(MANIFEST);
            if (!Files.exists(manifest, LinkOption.NOFOLLOW_LINKS)) return;
            String key = "custom:" + name;
            var data = parse(localBytes(manifest, MAX_MANIFEST), codec);
            found.put(key, new Pack(key, Source.CUSTOM, data, path, "", null));
        } else if (attributes.isRegularFile() && name.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            String stem = name.substring(0, name.length() - 4);
            String key = "custom:" + stem;
            if (!FileSources.validPack(stem) || found.containsKey(key)) return;
            try (ZipFile zip = new ZipFile(path.toFile())) {
                if (zip.size() > 65536) throw new IOException("ZIP 条目过多");
                ZipEntry manifest = zip.getEntry(MANIFEST);
                if (manifest == null) {
                    var nested = zip.stream().filter(e -> !e.isDirectory() && e.getName().endsWith("/" + MANIFEST)
                            && e.getName().indexOf('/') == e.getName().lastIndexOf('/')
                            && FileSources.validPack(e.getName().substring(0, e.getName().indexOf('/')))).limit(2).toList();
                    if (nested.size() != 1) throw new IOException("ZIP 缺少唯一包根");
                    manifest = nested.getFirst();
                }
                String base = manifest.getName().substring(0, manifest.getName().length() - MANIFEST.length());
                try (var input = zip.getInputStream(manifest)) {
                    found.put(key, new Pack(key, Source.CUSTOM, parse(limited(input, MAX_MANIFEST), codec), path, base, null));
                }
            }
        }
    }

    private static DataObject parse(byte[] bytes, DataObjectCodec codec) throws IOException {
        return JsonData.parse(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString(), codec);
    }

    static byte[] localBytes(Path file, int max) throws IOException {
        if (!FileSources.localAttributes(file).isRegularFile() || !file.equals(file.toRealPath()))
            throw new IOException("文件包含链接或别名");
        try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) { return limited(in, max); }
    }

    static byte[] limited(InputStream input, int max) throws IOException {
        byte[] data = input.readNBytes(max + 1);
        if (data.length > max) throw new IOException("文件超过读取上限");
        return data;
    }

    public static void validate(String path, boolean preview) {
        validate(path);
        if (preview && !Set.of("html", "css", "png", "jpg", "jpeg", "webp").contains(
                path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT)))
            throw new SecurityException("预览只支持静态文件");
    }

    static void validate(String path) {
        String[] parts = path.split("/", -1);
        for (String part : parts) {
            if (!FileSources.validName(part) || part.equals("..") || part.equals(".")
                    || part.toLowerCase(Locale.ROOT).endsWith(".zip")) throw new SecurityException("非法包内路径");
        }
        if (Set.of("server", "client", "preview", MANIFEST).contains(parts[0].toLowerCase(Locale.ROOT)))
            throw new SecurityException("不能指定其他文件根");
    }

    private Pack require(String key) {
        var pack = packs.get(key);
        if (pack == null) throw new SecurityException("控制包已下架");
        return pack;
    }

    private static void checkRoot(String root) {
        if (!Set.of("client", "server", "preview").contains(root)) throw new SecurityException("未知包内根");
    }

    public Path watch(String key, String root, String path) throws IOException {
        checkRoot(root);
        validate(path, root.equals("preview"));
        var pack = require(key);
        if (pack.disk == null) return null;
        checkDisk(pack.disk);
        if (!Files.isDirectory(pack.disk, LinkOption.NOFOLLOW_LINKS)) return pack.disk;
        Path file = pack.disk.resolve(root);
        for (String part : path.split("/")) {
            if (!FileSources.localAttributes(file).isDirectory()) throw new FileNotFoundException();
            file = file.resolve(part);
        }
        if (!FileSources.localAttributes(file).isRegularFile() || !file.equals(file.toRealPath()))
            throw new FileNotFoundException();
        return file;
    }

    public byte[] read(String key, String root, String path) throws IOException {
        checkRoot(root);
        validate(path, root.equals("preview"));
        var pack = require(key);
        String name = pack.prefix + root + "/" + path;
        int max = 4 * 1024 * 1024;
        if (pack.namespace != null) {
            try (var in = resources.open(GameResources.location(pack.namespace + ":" + name))) { return limited(in, max); }
        }
        checkDisk(pack.disk);
        if (Files.isDirectory(pack.disk, LinkOption.NOFOLLOW_LINKS)) {
            Path file = pack.disk.resolve(root);
            for (String part : path.split("/")) {
                if (!FileSources.localAttributes(file).isDirectory()) throw new FileNotFoundException();
                file = file.resolve(part);
            }
            return localBytes(file, max);
        }
        try (var zip = new ZipFile(pack.disk.toFile())) {
            var entry = zip.getEntry(name);
            if (entry == null || entry.isDirectory()) throw new FileNotFoundException();
            try (var in = zip.getInputStream(entry)) { return limited(in, max); }
        }
    }

    private static void checkDisk(Path disk) throws IOException {
        FileSources.localAttributes(disk.getParent().getParent());
        FileSources.localAttributes(disk.getParent());
        FileSources.localAttributes(disk);
        if (!disk.equals(disk.toRealPath())) throw new SecurityException("控制包根已变更");
    }

    public List<String> files(String key, String root) throws IOException {
        checkRoot(root);
        var pack = require(key);
        String prefix = pack.prefix + root + "/";
        var result = new TreeSet<String>();
        if (pack.namespace != null) {
            var entries = resources.listResources(pack.prefix + root, id -> id.getNamespace().equals(pack.namespace)
                    && id.getPath().startsWith(prefix));
            for (var id : entries.keySet()) result.add(id.getPath().substring(prefix.length()));
        } else {
            checkDisk(pack.disk);
            if (Files.isDirectory(pack.disk, LinkOption.NOFOLLOW_LINKS)) {
                Path folder = pack.disk.resolve(root);
                if (Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) {
                    try (var stream = Files.walk(folder)) {
                        for (var file : stream.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)).toList()) {
                            if (file.equals(file.toRealPath()) && FileSources.localAttributes(file).isRegularFile())
                                result.add(folder.relativize(file).toString().replace('\\','/'));
                        }
                    }
                }
            } else try (var zip = new ZipFile(pack.disk.toFile())) {
                zip.stream().filter(e -> !e.isDirectory() && e.getName().startsWith(prefix))
                        .forEach(e -> result.add(e.getName().substring(prefix.length())));
            }
        }
        result.removeIf(path -> {
            try { validate(path, root.equals("preview")); return false; }
            catch (SecurityException invalid) { return true; }
        });
        return List.copyOf(result);
    }
}
