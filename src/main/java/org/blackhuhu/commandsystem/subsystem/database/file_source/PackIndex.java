package org.blackhuhu.commandsystem.subsystem.database.file_source;

import com.mojang.logging.LogUtils;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.DataPackConfig;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.transfer.ControlPackTransfer.Version;
import org.blackhuhu.commandsystem.subsystem.backend.build_config.BuildTable;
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
    // 与公开清单分开保存。即使尚无旧清单，也可单独加载包根配置。
    private final Map<String, BuildDocument> builds;
    private final DataObject catalog;
    private final List<Registration> registrations;
    private final Map<String, Eligibility> eligibility;
    private final ResourceManager resources;
    private final Map<String,PackSchema.Layout> layouts = new java.util.concurrent.ConcurrentHashMap<>();
    private final PackSchema schema;

    record Pack(String key, Source source, DataObject manifest, Path disk, String prefix, String namespace) {}

    record Bundled(Pack pack, byte[] bytes) {}

    private PackIndex(Map<String, Pack> packs, ResourceManager resources, DataObjectCodec codec,
                      List<Registration> declarations, Map<String, BuildDocument> builds, PackSchema schema) {
        this.schema = schema;
        this.builds = Map.copyOf(builds);
        this.packs = Map.copyOf(packs);
        this.resources = resources;
        registrations = declarations.stream().map(r -> new Registration(
                r.key(), r.side(), r.required(), List.copyOf(r.templates()))).toList();
        var rules = new PackRules(registrations);
        var states = new HashMap<String, Eligibility>();
        for (String key : packs.keySet()) {
            try {
                if (schema == null) {
                    states.put(key, rules.check(files(key, ControlPack.CLIENT_ROOT), files(key, ControlPack.SERVER_ROOT)));
                } else {
                    var pack = require(key);
                    var layout = schema.new Layout(builds.get(key), path -> physicalRead(pack, path),
                            path -> exists(pack, path));
                    codec.encode(pack.manifest);
                    layouts.put(key, layout);
                    states.put(key, layout.eligibility);
                }
            } catch (IOException | RuntimeException malformed) {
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

    BuildDocument build(String key) {
        var current = layouts.get(key);
        return current == null ? builds.get(key) : current.document;
    }

    public List<Build.Registration> buildRegistrations() { return schema == null ? List.of() : schema.registrations(); }
    public boolean configured(String key) { return layouts.containsKey(key); }
    boolean unified() { return schema != null; }

    public void verifyBuild(String key) throws IOException {
        if (!selectable(key)) throw new SecurityException("控制包无效");
        if (configured(key)) {
            var layout = layouts.get(key);
            if (require(key).disk != null) layout.invalidate();
            layout.graph();
        }
    }

    public DataObject clientBuild(String key) throws IOException {
        if (!selectable(key) || !configured(key)) throw new SecurityException("缺少构建入口");
        return layouts.get(key).transfer();
    }

    /** 文件描述与 Build 交付必须使用同一个版本，先到的请求不应被另一个响应撤销。 */
    public Version clientVersion(String key, String path) throws IOException {
        var layout = layouts.get(key);
        if (layout == null || !selectable(key)) throw new SecurityException("未授权入口");
        var version = layout.graph().files().get(path);
        if (version == null) throw new SecurityException("不在公开文件范围");
        // 描述请求可能早于监听，或紧跟在编辑器的原子替换之后。磁盘已变化时重验整张授权图。
        if (require(key).disk != null) {
            String hash = com.google.common.hash.Hashing.sha256().hashBytes(layout.source.read(path)).toString();
            if (!hash.equals(version.sha256())) {
                layout.invalidate();
                version = layout.graph().files().get(path);
                if (version == null) throw new SecurityException("引用已经撤销");
            }
        }
        return version;
    }

    public void invalidateBuild(String key) {
        var layout = layouts.get(key);
        if (layout != null) layout.invalidate();
    }

    public void replaced(String key, String path) {
        var layout = layouts.get(key);
        if (layout != null) layout.replaced(path);
    }

    /** 仅观察已完成的校验，不让游戏线程为查询版本等待文件。 */
    public UUID publishedRevision(String key) {
        var layout = layouts.get(key);
        var current = layout == null ? null : layout.published();
        return current == null ? null : current.revision();
    }

    public boolean currentVersion(String key, String path, UUID revision) {
        var layout = layouts.get(key);
        var graph = layout == null ? null : layout.published();
        var version = graph == null ? null : graph.files().get(path);
        return version != null && version.revision().equals(revision);
    }

    public Map<Path,String> configFiles() {
        var files = new HashMap<Path,String>();
        for (String key : layouts.keySet()) {
            var path = configPath(key);
            if (path != null) files.put(path, key);
        }
        return files;
    }

    /** 后台准备，主线程提交。涉及清单、资格或物理根变化时交回完整扫描。 */
    public Runnable prepareUpdate(String key, Runnable rescan) throws IOException {
        var pack = require(key);
        var previous = layouts.get(key);
        if (previous == null || pack.disk == null) return rescan;
        if (!Files.isRegularFile(configPath(key), LinkOption.NOFOLLOW_LINKS)) return rescan;
        var nextDoc = BuildDocument.parse(previous.document.getClass(), physicalRead(pack, Build.FILE_NAME), previous.codec);
        if (!DataObjectContents.same(pack.manifest, nextDoc.snapshot().getObject(Build.MANIFEST))) return rescan;
        var next = schema.new Layout(nextDoc, previous.source, file -> exists(pack,file));
        if (!next.eligibility.equals(previous.eligibility)) return rescan;
        next.prepareAfter(previous);
        return () -> layouts.replace(key, previous, next);
    }

    public BuildTable serverBuild(String key) {
        return layouts.get(key).serverTable;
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
        return scan(config, resources, codec, registrations, null);
    }

    /** 与启动扫描共用一代索引。未装配 build 的宿主保留原扫描行为。 */
    public static PackIndex scan(Path config, ResourceManager resources, DataObjectCodec codec,
                                 List<Registration> registrations, Class<? extends BuildDocument> buildType) throws IOException {
        return scan(config, resources, codec, registrations, buildType, null);
    }

    public static PackIndex scan(Path config, ResourceManager resources, DataObjectCodec codec,
                                 List<Registration> registrations, Class<? extends BuildDocument> buildType,
                                 PackSchema schema) throws IOException {
        var builds = new Builds(buildType, codec, schema != null);
        var found = new TreeMap<String, Pack>();
        Path custom = config.resolve(CUSTOM_ROOT);
        try {
            DatabasePaths.requireDirectory(config);
            DatabasePaths.requireDirectory(custom);
            try (var paths = Files.list(custom)) {
                for (Path path : paths.sorted().toList()) {
                    try { local(found, path, codec, builds); }
                    catch (IOException | RuntimeException bad) { LOG.warn("跳过无效的自定义控制包 {}: {}", path, bad.getMessage()); }
                }
            }
        } catch (IOException | SecurityException bad) {
            LOG.warn("无法扫描自定义控制包 {}", custom, bad);
        }

        var bundled = bundled(resources, codec, builds);
        for (var entry : bundled) found.put(entry.pack.key, entry.pack);
        var result = new PackIndex(found, resources, codec, registrations, builds.loaded, schema);
        refreshMirror(config, resources, bundled, result);
        LOG.info("服务端控制包清单 {}", found.keySet());
        return result;
    }

    /** 进标题页前只导出本机模组提供的公开文件。这里不扫描 custom，也不发布可选包清单。 */
    public static void exportBuiltins(Path config, PackRepository repository, DataObjectCodec codec,
                                      Class<? extends BuildDocument> buildType, PackSchema schema) {
        repository.reload();
        repository.setSelected(DataPackConfig.DEFAULT.getEnabled());
        try (var data = new MultiPackResourceManager(PackType.SERVER_DATA, repository.openAllSelected())) {
            var builds = new Builds(buildType, codec, true);
            var bundles = bundled(data, codec, builds);
            var found = new TreeMap<String,Pack>();
            for (var item : bundles) found.put(item.pack.key, item.pack);
            refreshMirror(config, data, bundles, new PackIndex(found, data, codec, List.of(), builds.loaded, schema));
        }
    }

    private static void refreshMirror(Path config, ResourceManager resources, List<Bundled> packs, PackIndex index) {
        try {
            int refreshed = PackMirror.refresh(config, resources, packs, index);
            LOG.info("已刷新 {}/{} 个资源控制包的展示副本", refreshed, packs.size());
        } catch (IOException | RuntimeException bad) {
            LOG.warn("刷新内置包展示副本失败，仍使用数据包原件", bad);
        }
    }

    @FunctionalInterface
    private interface Bytes { byte[] read() throws IOException; }

    /** 解析失败仅影响当前配置，不使已有选包清单失效，也不从另一个同名来源补读。 */
    private static final class Builds {
        final Map<String, BuildDocument> loaded = new HashMap<>();
        final Class<? extends BuildDocument> type;
        final DataObjectCodec codec;

        final boolean unified;

        Builds(Class<? extends BuildDocument> type, DataObjectCodec codec, boolean unified) {
            this.unified = unified;
            this.type = type;
            this.codec = codec;
        }

        Pack pack(String key, Source origin, Path disk, String prefix, String namespace) {
            var document = loaded.get(key);
            if (document == null) return null;
            return new Pack(key, origin, document.snapshot().getObject(Build.MANIFEST), disk, prefix, namespace);
        }

        void read(String key, Bytes source) {
            try {
                loaded.put(key, BuildDocument.parse(type, source.read(), codec));
            } catch (IOException | RuntimeException failure) {
                LOG.warn("无法读取控制包 {} 的 {}，跳过此配置，原因是 {}", key, Build.FILE_NAME, failure.getMessage());
            }
        }
    }

    /** 标题页导出与服务端选包共用包根、命名空间和清单校验。 */
    private static List<Bundled> bundled(ResourceManager resources, DataObjectCodec codec, Builds builds) {
        boolean readBuilds = builds != null && builds.type != null;
        var manifests = resources.listResources(RESOURCE_ROOT, id -> {
            String path = id.getPath();
            return path.startsWith(RESOURCE_ROOT + "/")
                    && (!builds.unified && path.endsWith("/" + MANIFEST) || readBuilds && path.endsWith("/" + Build.FILE_NAME))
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
            if (path.endsWith("/" + Build.FILE_NAME)) {
                if (builds.unified) {
                    try (var in = entry.getValue().open()) {
                        byte[] bytes = limited(in, BuildDocument.MAX_BYTES);
                        builds.read(key, () -> bytes);
                        var pack = builds.pack(key, Source.RESOURCE, null, path.substring(0, last+1), id.getNamespace());
                        if (pack != null) result.add(new Bundled(pack, bytes));
                    } catch (IOException | RuntimeException bad) {
                        LOG.warn("跳过无效资源包 {}", id, bad);
                    }
                    continue;
                }
                builds.read(key, () -> {
                    try (var stream = entry.getValue().open()) { return limited(stream, BuildDocument.MAX_BYTES); }
                });
                continue;
            }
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

    private static void local(Map<String, Pack> found, Path path, DataObjectCodec codec, Builds builds) throws IOException {
        String name = path.getFileName().toString();
        var attributes = FileSources.localAttributes(path);
        if (!FileSources.validPack(name) || !path.equals(path.toRealPath())) return;
        if (attributes.isDirectory()) {
            String key = "custom:" + name;
            Path build = path.resolve(Build.FILE_NAME);
            if (builds.type != null && Files.exists(build, LinkOption.NOFOLLOW_LINKS)) {
                builds.read(key, () -> localBytes(build, BuildDocument.MAX_BYTES));
            }
            if (builds.unified) {
                var pack = builds.pack(key, Source.CUSTOM, path, "", null);
                if (pack != null) found.put(key, pack);
                return;
            }
            Path manifest = path.resolve(MANIFEST);
            if (!Files.exists(manifest, LinkOption.NOFOLLOW_LINKS)) return;
            var data = parse(localBytes(manifest, MAX_MANIFEST), codec);
            found.put(key, new Pack(key, Source.CUSTOM, data, path, "", null));
        } else if (attributes.isRegularFile() && name.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            String stem = name.substring(0, name.length() - 4);
            String key = "custom:" + stem;
            if (!FileSources.validPack(stem) || found.containsKey(key)) return;
            try (ZipFile zip = new ZipFile(path.toFile())) {
                if (zip.size() > 65536) throw new IOException("ZIP 条目过多");
                ZipEntry manifest = builds.unified ? null : rootEntry(zip, MANIFEST);
                if (manifest == null && (builds.type == null || builds.loaded.containsKey(key))) return;
                var root = manifest == null ? rootEntry(zip, Build.FILE_NAME) : manifest;
                if (root == null) return;
                String base = root.getName().substring(0, root.getName().lastIndexOf('/') + 1);
                if (manifest != null) {
                    try (var input = zip.getInputStream(manifest)) {
                        found.put(key, new Pack(key, Source.CUSTOM, parse(limited(input, MAX_MANIFEST), codec), path, base, null));
                    }
                    // 目录只有配置而实际清单来自 ZIP 时，不能借用那个目录的配置。
                    builds.loaded.remove(key);
                }
                var build = zip.getEntry(base + Build.FILE_NAME);
                if (builds.type != null && build != null && !build.isDirectory()) {
                    builds.read(key, () -> {
                        try (var in = zip.getInputStream(build)) { return limited(in, BuildDocument.MAX_BYTES); }
                    });
                    if (builds.unified) {
                        var pack = builds.pack(key, Source.CUSTOM, path, base, null);
                        if (pack != null) found.put(key, pack);
                    }
                }
            }
        }
    }

    private static ZipEntry rootEntry(ZipFile zip, String file) throws IOException {
        var direct = zip.getEntry(file);
        if (direct != null && !direct.isDirectory()) return direct;
        var nested = zip.stream().filter(e -> !e.isDirectory() && e.getName().endsWith("/" + file)
                && e.getName().indexOf('/') == e.getName().lastIndexOf('/')
                && FileSources.validPack(e.getName().substring(0, e.getName().indexOf('/')))).limit(2).toList();
        if (nested.size() > 1) throw new IOException("ZIP 缺少唯一包根");
        return nested.isEmpty() ? null : nested.getFirst();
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

    /** 新版路径均从同一包根开始。目录名不再授予权限。 */
    public static void validateEntry(String path) {
        String[] parts = path.split("/", -1);
        for (String part : parts) {
            if (!FileSources.validName(part) || part.equals("..") || part.equals(".")
                    || part.toLowerCase(Locale.ROOT).endsWith(".zip")) throw new SecurityException("非法包内路径");
        }
        if (Set.of("preview", Build.FILE_NAME, MANIFEST).contains(parts[0].toLowerCase(Locale.ROOT)))
            throw new SecurityException("内部配置和预览不属于正式入口");
    }

    static void validate(String path) {
        validateEntry(path);
    }

    private Pack require(String key) {
        var pack = packs.get(key);
        if (pack == null) throw new SecurityException("控制包已下架");
        return pack;
    }

    private static void checkRoot(String root) {
        if (!Set.of("client", "server", "preview").contains(root)) throw new SecurityException("未知包内根");
    }

    PackSchema.Layout layout(String key) { return layouts.get(key); }

    private boolean exists(Pack pack, String path) {
        try {
            if (pack.namespace != null) return resources.getResource(GameResources.location(pack.namespace + ":" + pack.prefix + path)).isPresent();
            if (Files.isDirectory(pack.disk, LinkOption.NOFOLLOW_LINKS)) return diskPath(pack, path) != null;
            try (var zip = new ZipFile(pack.disk.toFile())) {
                var item = zip.getEntry(pack.prefix + path);
                return item != null && !item.isDirectory();
            }
        } catch (IOException | RuntimeException invalid) { return false; }
    }

    private static Path diskPath(Pack pack, String path) throws IOException {
        checkDisk(pack.disk);
        Path file = pack.disk;
        for (String part : path.split("/")) {
            if (!FileSources.localAttributes(file).isDirectory()) throw new FileNotFoundException();
            file = file.resolve(part);
        }
        if (!FileSources.localAttributes(file).isRegularFile() || !file.equals(file.toRealPath()))
            throw new FileNotFoundException();
        return file;
    }

    /** 只在服务端内部监控当前包根。 */
    public Path configPath(String key) {
        Path file = require(key).disk;
        if (file == null) return null;
        return Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS) ? file.resolve(Build.FILE_NAME) : file;
    }

    private String relative(String key, String root, String path) throws IOException {
        checkRoot(root);
        validate(path, root.equals("preview"));
        if (root.equals("preview") || schema == null) return root + "/" + path;
        var layout = layouts.get(key);
        if (layout == null || !(root.equals("client") ? layout.graph().files().containsKey(path)
                : layout.graph().server().contains(path))) throw new SecurityException("未授权入口");
        return path;
    }

    /** 在异步核验完成后安装对应版本的监听。此处不触发依赖扫描。 */
    public Path watchPublished(String key, String path, UUID revision) throws IOException {
        if (!currentVersion(key, path, revision)) throw new SecurityException("公开版本已撤销");
        return watchPath(require(key), path);
    }

    public Path watch(String key, String root, String path) throws IOException {
        return watchPath(require(key), relative(key, root, path));
    }

    private static Path watchPath(Pack pack, String location) throws IOException {
        if (pack.disk == null) return null;
        checkDisk(pack.disk);
        return Files.isDirectory(pack.disk, LinkOption.NOFOLLOW_LINKS) ? diskPath(pack, location) : pack.disk;
    }

    public byte[] read(String key, String root, String path) throws IOException {
        String location = relative(key, root, path);
        return physicalRead(require(key), location);
    }

    private byte[] physicalRead(Pack pack, String location) throws IOException {
        String name = pack.prefix + location;
        int max = 4 * 1024 * 1024;
        if (pack.namespace != null) {
            try (var in = resources.open(GameResources.location(pack.namespace + ":" + name))) { return limited(in, max); }
        }
        checkDisk(pack.disk);
        if (Files.isDirectory(pack.disk, LinkOption.NOFOLLOW_LINKS)) {
            return localBytes(diskPath(pack, location), max);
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
        if (schema != null && !root.equals("preview")) {
            var layout = layouts.get(key);
            if (layout == null) throw new SecurityException("未授权入口");
            return List.copyOf(root.equals("client") ? layout.graph().files().keySet() : layout.graph().server());
        }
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
