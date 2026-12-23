package org.blackhuhu.commandsystem.subsystem.file_save.defaults;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.file_reader_write.JsonFileReader;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** 同一轮资源清单只扫描、解析一次。写盘和后续选版使用相同的结果。 */
public final class BuildResources {
    private static final System.Logger LOG = System.getLogger(BuildResources.class.getName());
    private record Template(byte[] bytes, DataObject manifest) {}

    private final ResourceManager resources;
    private final Map<String, Map<ResourceLocation, DataObject>> folders = new HashMap<>();
    private final Map<ResourceLocation, Template> templates = new HashMap<>();

    public BuildResources(ResourceManager resources) {
        this.resources = resources;
    }

    public ResourceManager manager() { return resources; }

    public synchronized Map<ResourceLocation, DataObject> manifests(String folder) {
        if (!BuildFiles.relativeFile(folder)) throw new IllegalArgumentException("无效的资源目录 " + folder);
        return folders.computeIfAbsent(folder, this::scan);
    }

    private Map<ResourceLocation, DataObject> scan(String folder) {
        var result = new LinkedHashMap<ResourceLocation, DataObject>();
        resources.listResources(folder, id -> id.getPath().endsWith("/build.json"))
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
        try (var input = resources.open(id)) {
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
    }
}
