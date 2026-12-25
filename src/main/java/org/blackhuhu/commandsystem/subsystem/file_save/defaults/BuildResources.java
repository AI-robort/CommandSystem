package org.blackhuhu.commandsystem.subsystem.file_save.defaults;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.database.file.DefaultBuild;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.file_reader_write.JsonFileReader;
import org.blackhuhu.commandsystem.util.Side;

import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

/** 同一轮资源清单只扫描、解析一次。写盘和后续选版使用相同的结果。 */
public final class BuildResources {
    private static final System.Logger LOG = System.getLogger(BuildResources.class.getName());
    private record Template(byte[] bytes, DataObject manifest) {}

    private final ResourceManager resources;
    private final Map<ResourceLocation, Resource> sharedManifests;
    private final Map<String, Map<ResourceLocation, DataObject>> folders = new HashMap<>();
    private final Map<ResourceLocation, Template> templates = new HashMap<>();

    public BuildResources(ResourceManager resources, Side side) {
        this.resources = resources;
        sharedManifests = side == Side.SERVER ? sharedManifests(resources) : Map.of();
    }

    public ResourceManager manager() { return resources; }

    /** 服务端也从本端启用的资源包查找公共清单。只补入 build.json，不开放客户端业务文件。 */
    private static Map<ResourceLocation, Resource> sharedManifests(ResourceManager resources) {
        var result = new HashMap<ResourceLocation, Resource>();
        resources.listPacks().forEachOrdered(pack -> {
            var type = PackType.CLIENT_RESOURCES;
            for (String namespace : pack.getNamespaces(type)) {
                pack.listResources(type, namespace, "control_pack", (id, open) -> {
                    if (id.getPath().startsWith("control_pack/") && id.getPath().endsWith("/build.json"))
                        result.put(id, new Resource(pack, open));
                });
            }
        });
        return Map.copyOf(result);
    }

    public Optional<Resource> getResource(ResourceLocation id) {
        var template = sharedManifests.get(id);
        return template == null ? resources.getResource(id) : Optional.of(template);
    }

    Map<ResourceLocation, Resource> listResources(String folder, Predicate<ResourceLocation> accepts) {
        var entries = resources.listResources(folder, accepts);
        if (sharedManifests.isEmpty() || !(folder.equals("control_pack") || folder.startsWith("control_pack/")))
            return entries;
        var result = new LinkedHashMap<>(entries);
        sharedManifests.forEach((id, resource) -> {
            if (id.getPath().startsWith(folder + "/") && accepts.test(id)) result.put(id, resource);
        });
        return result;
    }

    /** 整个模组只有 assets 下的一份根清单。普通业务资源仍由各端自己的资源管理器选择。 */
    public DataObject rootSection(Side side) {
        try (var input = openRoot(side)) {
            int limit = DataObjectTypeRegister.shared().limits().objectBytes();
            var document = JsonFileReader.readBytes(input.readNBytes(limit + 1));
            return document.get(side.directory()).map(value -> value.toJava(DataObject.class))
                    .orElseGet(org.blackhuhu.commandsystem.util.data_object.DataObject::new);
        } catch (IOException | RuntimeException invalid) {
            LOG.log(System.Logger.Level.WARNING, "无法读取 " + DefaultBuild.RESOURCE + " 的 " + side.directory(), invalid);
            return IssuedHandle.error("BUILD_UNAVAILABLE");
        }
    }

    private InputStream openRoot(Side side) throws IOException {
        if (side == Side.CLIENT) return resources.open(DefaultBuild.RESOURCE);
        // 服务端的普通 open 只查 data。沿用 Minecraft 的包优先级，在本端已启用的包中取同一 assets 文件。
        for (var pack : resources.listPacks().toList().reversed()) {
            var open = pack.getResource(PackType.CLIENT_RESOURCES, DefaultBuild.RESOURCE);
            if (open != null) return open.get();
        }
        throw new FileNotFoundException(DefaultBuild.RESOURCE.toString());
    }

    public synchronized Map<ResourceLocation, DataObject> manifests(String folder) {
        if (!BuildFiles.relativeFile(folder)) throw new IllegalArgumentException("无效的资源目录 " + folder);
        return folders.computeIfAbsent(folder, this::scan);
    }

    private Map<ResourceLocation, DataObject> scan(String folder) {
        var result = new LinkedHashMap<ResourceLocation, DataObject>();
        listResources(folder, id -> !DefaultBuild.RESOURCE.equals(id) && id.getPath().endsWith("/build.json"))
                .keySet().stream().sorted().forEach(id -> {
                    try {
                        result.put(id, read(id).manifest());
                    } catch (IOException | RuntimeException error) {
                        LOG.log(System.Logger.Level.WARNING, "跳过资源清单 " + id + "，" + error.getMessage());
                    }
                });
        return Collections.unmodifiableMap(result);
    }

    private Template read(ResourceLocation id) throws IOException {
        var cached = templates.get(id);
        if (cached != null) return cached;
        if (!BuildFiles.relativeFile(id.getNamespace()) || !BuildFiles.relativeFile(id.getPath()))
            throw new IOException("无效的清单路径 " + id);
        try (var input = getResource(id).orElseThrow(() -> new FileNotFoundException(id.toString())).open()) {
            int limit = DataObjectTypeRegister.shared().limits().objectBytes();
            byte[] bytes = input.readNBytes(limit + 1);
            // 先验证再发布，防止损坏的模板成为本地清单。
            var template = new Template(bytes, JsonFileReader.readBytes(bytes));
            templates.put(id, template);
            return template;
        }
    }

    ByteArrayInputStream template(ResourceLocation id) throws IOException {
        return new ByteArrayInputStream(read(id).bytes());
    }

    boolean unchanged(Path file, ResourceLocation id) throws IOException {
        var cached = templates.get(id);
        return cached != null && Files.size(file) == cached.bytes().length
                && Arrays.equals(cached.bytes(), Files.readAllBytes(file));
    }

    /** 选版只需要解析结果，副本发布后即丢弃原始字节。 */
    public void finish() {
        templates.clear();
        folders.clear();
    }
}
