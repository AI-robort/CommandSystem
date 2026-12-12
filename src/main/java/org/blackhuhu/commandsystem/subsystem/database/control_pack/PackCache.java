package org.blackhuhu.commandsystem.subsystem.database.control_pack;

import com.google.common.hash.Hasher;
import com.google.common.hash.Hashing;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheRegistry;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheRegistry.StoreInfo;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheStore;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType.Definition;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackRegistry.MethodInfo;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker.Format;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;

import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.WeakHashMap;
import java.util.function.Function;

/** 控制包私有的依赖格式。磁盘层只管理不透明的入口和正文，不解释包键、ZIP 或方法间关系。 */
final class PackCache {
    record Slot<T>(ResourceCacheStore store, String entry, int limit,
                   Function<T, byte[]> encode, Function<byte[], T> decode) {}
    record Hit<T>(PackInputs.Trace trace, T value) {}

    private final DataObjectCodec objects;
    private final Map<String, MethodInfo> methods;
    private final Map<String, Slot<DataObject>> data = new HashMap<>();
    private final Map<Format, Slot<List<String>>> lists = new HashMap<>();
    private final Map<Format, ResourceCacheStore> products = new HashMap<>();
    // 多份外观可以依赖同一业务快照。只在工作线程复用其内容摘要，不阻止旧快照回收。
    private final Map<DataObject, String> fingerprints = new WeakHashMap<>();

    PackCache(ControlPackRegistryImpl registry, DataObjectCodec objects, ResourceCacheRegistry cache) {
        this.objects = objects;
        methods = registry.methods();
        if (cache == null) return;
        methods.forEach((name, info) -> {
            var format = new Definition("control_pack.data." + name, objects.formatVersion());
            var store = cache.registerStore(new StoreInfo(format, registry.side(), registry.side(),
                    info.provider(), info.implementationVersion()));
            data.put(name, new Slot<>(store, "", objects.limits().objectBytes(), objects::encode, objects::decode));
        });
        registry.renderBakers().values().forEach(info -> {
            var format = info.format();
            var listing = new Definition("control_pack.entries." + format.type(), format.version());
            var store = cache.registerStore(new StoreInfo(listing, Side.SERVER, Side.SERVER,
                    info.provider(), info.implementationVersion()));
            lists.put(format, new Slot<>(store, "", objects.limits().objectBytes(),
                    names -> objects.encode(objects.builder().put("entries", names).build()), this::decodeList));
            products.put(format, cache.registerStore(new StoreInfo(new Definition(format.type(), format.version()),
                    Side.SERVER, Side.CLIENT, info.provider(), info.implementationVersion())));
        });
    }

    Slot<DataObject> method(String key) { return data.get(key); }
    Slot<List<String>> listing(Format format) { return lists.get(format); }
    Slot<RenderProducts.Product> product(Format format, String name) {
        var store = products.get(format);
        if (store == null) return null;
        return new Slot<>(store, name, RenderProducts.MAX_BYTES, RenderProducts.Product::bytes,
                bytes -> new RenderProducts.Product(format, bytes));
    }

    private List<String> decodeList(byte[] bytes) {
        var names = new LinkedHashSet<String>();
        for (var value : objects.decode(bytes).getList("entries")) {
            var name = string(value);
            if (name.isBlank() || !names.add(name)) throw new IllegalArgumentException("无效的外观清单");
        }
        return List.copyOf(names);
    }

    private String string(DataValue value) {
        return objects.builder().put("v", value).build().getString("v");
    }

    private String id(String pack, PackSources.Identity source, Slot<?> slot) {
        // 包键不接受斜线，来源是定长摘要，剩下的条目名整体作为不透明字符串。
        return pack + "/" + source.persistent() + "/" + slot.entry;
    }

    <T> Hit<T> restore(Slot<T> slot, String pack, PackSources.Identity source,
                       PackInputs.Verification verify, PackInputs.Resolve resolve) throws IOException {
        if (slot == null) return null;
        var memo = slot.store.lookup(id(pack, source, slot)).orElse(null);
        if (memo == null || memo.artifact().sizeBytes() > slot.limit) return null;
        try {
            DataObject inputs = memo.inputs();
            if (inputs.getInt("schema") != 1 || !inputs.getString("source").equals(source.persistent())) return null;
            Map<String, String> files = new HashMap<>();
            for (var item : inputs.getObject("files").values().entrySet()) {
                // 磁盘记录也必须重新经过包内路径校验，不能让损坏的索引绕过 Input。
                files.put(PackSources.path(item.getKey()), string(item.getValue()));
            }
            Map<String, List<String>> folders = new HashMap<>();
            var directories = inputs.getObject("directories");
            for (var name : directories.values().keySet()) {
                if (!name.startsWith("/")) return null;
                String prefix = PackSources.prefix(name.substring(1));
                if (!name.equals("/" + prefix)) return null;
                folders.put(prefix, directories.getList(name.replace(".", "\\.")).stream().map(this::string).toList());
            }
            if (!verify.matches(new PackInputs.Trace(files, folders, Map.of()))) return null;
            Map<String, DataObject> dependencies = new HashMap<>();
            for (var item : inputs.getObject("dependencies").values().entrySet()) {
                if (!methods.containsKey(item.getKey())) return null;
                var value = resolve.get(item.getKey());
                if (!dependency(item.getKey(), value).equals(string(item.getValue()))) return null;
                dependencies.put(item.getKey(), value);
            }
            var stream = slot.store.open(memo.artifact()).orElse(null);
            if (stream == null) return null;
            try (stream) {
                int length = Math.toIntExact(memo.artifact().sizeBytes());
                byte[] bytes = stream.readNBytes(length);
                if (bytes.length != length || stream.read() != -1) return null;
                var trace = new PackInputs.Trace(Map.copyOf(files), Map.copyOf(folders), Map.copyOf(dependencies));
                return new Hit<>(trace, slot.decode.apply(bytes));
            }
        } catch (IllegalArgumentException | NoSuchElementException | ArithmeticException invalid) {
            return null;
        }
    }

    <T> void save(Slot<T> slot, PackBakes.Result<T> result) throws IOException {
        if (slot == null) return;
        var trace = result.trace();
        Map<String, List<String>> directories = new LinkedHashMap<>();
        trace.folders().forEach((prefix, names) -> directories.put("/" + prefix, names));
        Map<String, String> dependencies = new LinkedHashMap<>();
        trace.data().forEach((name, value) -> dependencies.put(name, dependency(name, value)));
        var inputs = objects.fromMap(Map.of("schema", 1, "source", result.source().persistent(),
                "files", trace.hashes(), "directories", directories, "dependencies", dependencies));
        byte[] bytes = slot.encode.apply(result.value());
        slot.store.write(id(result.pack(), result.source(), slot), inputs, output -> output.write(bytes));
    }

    /** 依赖只看声明版本及有序字段内容。对象协议正文仍完整保存修订号，不能用它判定输入变化。 */
    private String dependency(String name, DataObject value) {
        MethodInfo info = methods.get(name);
        Hasher digest = Hashing.sha256().newHasher();
        text(digest, info.provider());
        text(digest, info.implementationVersion());
        text(digest, fingerprints.computeIfAbsent(value, object -> {
            Hasher content = Hashing.sha256().newHasher();
            fields(content, object);
            return content.hash().toString();
        }));
        return digest.hash().toString();
    }

    private static void text(Hasher hash, String text) {
        hash.putInt(text.length()).putUnencodedChars(text);
    }

    private void fields(Hasher hash, DataObject object) {
        hash.putInt(object.values().size());
        object.values().forEach((name, value) -> {
            text(hash, name);
            field(hash, value);
        });
    }

    private void field(Hasher hash, DataValue value) {
        text(hash, value.type().id());
        hash.putInt(value.type().version());
        if (DataTypes.OBJECT.equals(value.type())) {
            fields(hash, objects.decode(value.bytes()));
        } else if (DataTypes.LIST.equals(value.type())) {
            var list = objects.builder().put("v", value).build().getList("v");
            hash.putInt(list.size());
            list.forEach(element -> field(hash, element));
        } else {
            byte[] bytes = value.bytes();
            hash.putInt(bytes.length).putBytes(bytes);
        }
    }
}
