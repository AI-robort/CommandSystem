package org.blackhuhu.commandsystem.database.chunk;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.world.level.ChunkPos;
import org.blackhuhu.commandsystem.api.subsystem.chunk.ChunkRequest;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 一个账号中的一项来源。来源键同时是节点子键，接收人只用于恢复指定连接的同步。 */
record ChunkOrder(String key, ResourceLocation dimension, Set<ChunkPos> chunks, boolean force,
                  FullChunkStatus level, boolean visible, boolean sync, UUID recipient, long version)
        implements ChunkRequest {
    private static final Set<String> FIELDS = Set.of("dimension", "chunks", "force", "level", "visible", "sync");

    static String key(String key) {
        if (key.isBlank() || !key.equals(key.strip()) || key.length() > 256 || key.startsWith("/")
                || key.contains(":/") || key.indexOf('\\') >= 0 || key.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("无效的区块请求键");
        for (String part : key.split("/", -1))
            if (part.isBlank() || part.equals(".") || part.equals("..")) throw new IllegalArgumentException("无效的区块请求键");
        return key;
    }

    static ResourceLocation dimension(DataObject input) {
        var id = ResourceLocation.tryParse(input.get("dimension").orElseThrow().toJava(String.class));
        if (id == null) throw new IllegalArgumentException("无效的维度");
        return id;
    }

    static ChunkPos pos(DataObject input) {
        return new ChunkPos(coord(input, "x"), coord(input, "z"));
    }

    private static int coord(DataObject input, String key) {
        Object raw = input.get(key).orElseThrow().toJava(Object.class);
        if (!(raw instanceof Long || raw instanceof Integer)) throw new IllegalArgumentException("需要整数区块坐标");
        long value = ((Number) raw).longValue();
        // 先限制区块坐标，防止转换为方块坐标时溢出后绕回世界内。
        if (value < -1_875_000 || value >= 1_875_000) throw new IllegalArgumentException("区块坐标越界");
        return (int) value;
    }

    static ChunkOrder parse(String key, DataObject data, UUID player, long version) {
        if (!FIELDS.containsAll(data.values().keySet())) throw new IllegalArgumentException("未知的区块参数");
        var level = FullChunkStatus.valueOf(data.get("level").orElseThrow().toJava(String.class));
        if (level == FullChunkStatus.INACCESSIBLE || version <= 0) throw new IllegalArgumentException("无效的区块等级或版本");
        var points = new LinkedHashSet<ChunkPos>();
        List<?> list = data.get("chunks").orElseThrow().toJava(List.class);
        // status 最多包含请求、就绪和已发送三份坐标表。每个坐标占一个对象与两个数值。
        if (list.size() > (DataObjectTypeRegister.shared().limits().elements() - 32) / 9)
            throw new IllegalArgumentException("区块状态超出单次协议容量");
        for (Object raw : list) {
            var point = ((ValueContainer) raw).toJava(DataObject.class);
            if (point.values().size() != 2) throw new IllegalArgumentException("需要 x、z 坐标");
            points.add(pos(point));
        }
        if (points.isEmpty()) throw new IllegalArgumentException("需要非空区块列表");
        boolean sync = flag(data, "sync");
        if (sync && player == null) throw new IllegalArgumentException("同步必须指定接收玩家");
        return new ChunkOrder(key(key), dimension(data), Collections.unmodifiableSet(points), flag(data, "force"),
                level, flag(data, "visible"), sync, sync ? player : null, version);
    }

    private static boolean flag(DataObject data, String key) {
        return data.get(key).map(f -> f.toJava(Boolean.class)).orElse(false);
    }

    ChunkOrder nextVersion() {
        return new ChunkOrder(key, dimension, chunks, force, level, visible, sync, recipient, version + 1);
    }

    static ChunkOrder restore(String key, DataObject data) {
        return parse(key, data.without("version").without("recipient"),
                data.get("recipient").map(field -> field.toJava(UUID.class)).orElse(null),
                data.get("version").orElseThrow().toJava(Long.class));
    }

    static Map<String, Object> coords(ChunkPos pos) {
        return Map.of("x", pos.x, "z", pos.z);
    }

    static DataObject object(Map<String, ?> fields) {
        return BuiltinCodecs.fromMap(DataObjectTypeRegister.shared(), fields);
    }

    DataObject snapshot() {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("dimension", dimension.toString());
        fields.put("chunks", chunks.stream().map(ChunkOrder::coords).toList());
        fields.put("force", force);
        fields.put("level", level.name());
        fields.put("sync", sync);
        fields.put("visible", visible);
        fields.put("version", version);
        if (recipient != null) fields.put("recipient", recipient);
        return object(fields);
    }
}
