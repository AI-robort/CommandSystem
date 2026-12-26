package org.blackhuhu.commandsystem.database.chunk;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 账号范围内的持久坐标。世界由所属账号表决定。 */
record ChunkKey(ResourceLocation dimension, ChunkPos pos) {
    static ChunkKey read(DataObject input) {
        return new ChunkKey(ChunkOrder.dimension(input), ChunkOrder.pos(input));
    }

    Map<String, Object> fields() {
        return Map.of("dimension", dimension.toString(), "x", pos.x, "z", pos.z);
    }

    static DataObject list(Set<ChunkKey> keys) {
        return ChunkOrder.object(Map.of("chunks", keys.stream().map(ChunkKey::fields).toList()));
    }

    static Set<ChunkKey> parse(DataObject input) {
        var keys = new LinkedHashSet<ChunkKey>();
        for (Object item : input.get("chunks").orElseThrow().toJava(List.class))
            keys.add(read(((ValueContainer) item).toJava(DataObject.class)));
        return Set.copyOf(keys);
    }
}
