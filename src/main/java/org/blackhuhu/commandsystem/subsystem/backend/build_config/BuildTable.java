package org.blackhuhu.commandsystem.subsystem.backend.build_config;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.BuildEntry;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.subsystem.database.file_source.PackIndex;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.blackhuhu.commandsystem.util.file_web.FileKey;

import java.util.*;

import static org.blackhuhu.commandsystem.api.database.command_system.build_config.Build.*;

/** 已按宿主逻辑端投影的入口。只保留本端可见数据，不保存原始配置或文件网。 */
public final class BuildTable {
    private static final Set<String> RESERVED = Set.of(MANIFEST, CLIENT_BUILD, SERVER_BUILD, COMMON_BUILD, "modules");
    private final Map<String, DataObject> groups;
    private final Map<String, Map<String, BuildEntry>> entries;
    private final Scope scope;
    private final Side side;

    private BuildTable(Scope scope, Side side, DataObject common, DataObject own) {
        if (side == Side.COMMON) throw new IllegalArgumentException("构建需要具体逻辑端");
        this.scope = Objects.requireNonNull(scope);
        this.side = Objects.requireNonNull(side);
        var codec = DataObjectContents.codecOf(common).orElseThrow();
        var parsed = new LinkedHashMap<String, Map<String, BuildEntry>>();
        merge(parsed, common, codec);
        merge(parsed, own, codec);
        entries = Collections.unmodifiableMap(parsed);
        var normalized = new LinkedHashMap<String, DataObject>();
        parsed.forEach((name, group) -> {
            var fields = new LinkedHashMap<String, DataObject>();
            group.forEach((key, entry) -> fields.put(key, codec.builder().put("path", entry.path())
                    .put("params", entry.params()).build()));
            normalized.put(name, DataObjectContents.readOnly(codec.fromMap(fields)));
        });
        groups = Collections.unmodifiableMap(normalized);
    }

    public static BuildTable of(Scope scope, Side side, DataObject document) {
        var empty = DataObjectContents.codecOf(document).orElseThrow().builder().build();
        return new BuildTable(scope, side, section(document, COMMON_BUILD, empty),
                section(document, side == Side.CLIENT ? CLIENT_BUILD : SERVER_BUILD, empty));
    }

    public static BuildTable clientPack(DataObject common, DataObject client) {
        return new BuildTable(Scope.CONTROL_PACK, Side.CLIENT, common, client);
    }

    private static DataObject section(DataObject doc, String key, DataObject empty) {
        return doc.values().containsKey(key) ? doc.getObject(key) : empty;
    }

    public static String key(String name) {
        if (name.isBlank() || name.equals(".") || name.equals("..") || name.contains("/") || name.contains("\\")
                || name.contains(":") || name.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("非法构建键 " + name);
        return name;
    }

    private void merge(Map<String, Map<String, BuildEntry>> result, DataObject section, DataObjectCodec codec) {
        var empty = DataObjectContents.readOnly(codec.builder().build());
        section.values().forEach((module, rawGroup) -> {
            if (RESERVED.contains(key(module))) throw new IllegalArgumentException("保留的模块键 " + module);
            var group = codec.registry().toJava(rawGroup, DataObject.class);
            if (group.values().isEmpty()) return;
            var out = result.computeIfAbsent(module, ignored -> new LinkedHashMap<>());
            group.values().forEach((name, raw) -> {
                key(name);
                String file;
                DataObject params = empty;
                if (DataTypes.STRING.equals(raw.type())) {
                    file = codec.registry().toJava(raw, String.class);
                } else {
                    var item = codec.registry().toJava(raw, DataObject.class);
                    if (!item.values().containsKey("path") || !Set.of("path", "params").containsAll(item.values().keySet()))
                        throw new IllegalArgumentException("缺少 path 或入口字段无效 " + module + "/" + name);
                    file = item.getString("path");
                    params = DataObjectContents.readOnly(section(item, "params", empty));
                }
                if (out.putIfAbsent(name, new BuildEntry(resolve(file), params)) != null)
                    throw new IllegalArgumentException("重复的公共与本端入口 " + module + "/" + name);
            });
        });
    }

    private String resolve(String path) {
        if (scope == Scope.CONTROL_PACK) {
            PackIndex.validateEntry(path);
            return ControlPack.KEY + ":" + path;
        }
        if (path.startsWith(ControlPack.KEY + ":") || path.startsWith("controlPackPreview:")
                || path.startsWith("command_system:") || path.startsWith(KEY + ":")
                || path.startsWith("cache:") || !FileKey.normalize(path).equals(path))
            throw new IllegalArgumentException("项目入口不允许该路径 " + path);
        return path;
    }

    public Scope scope() { return scope; }
    public Side side() { return side; }
    DataObject group(String module) { return groups.get(key(module)); }
    BuildEntry entry(String module, String name) {
        return entries.getOrDefault(key(module), Map.of()).get(key(name));
    }

    public Map<String, DataObject> groups() { return groups; }

    boolean same(BuildTable other, String module, String name) {
        if (scope != other.scope || side != other.side) return false;
        if (name == null) {
            var a = group(module);
            var b = other.group(module);
            return a == b || a != null && b != null && DataObjectContents.same(a, b);
        }
        var a = entry(module, name);
        var b = other.entry(module, name);
        return a == b || a != null && b != null && a.path().equals(b.path())
                && DataObjectContents.same(a.params(), b.params());
    }
}
