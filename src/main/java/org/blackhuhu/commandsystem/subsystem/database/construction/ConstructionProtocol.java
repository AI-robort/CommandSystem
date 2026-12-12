package org.blackhuhu.commandsystem.subsystem.database.construction;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.phys.AABB;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.construction.ConstructionView.Site;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.Tag;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 数据库通道负责分块和重组。 */
final class ConstructionProtocol {
    static final String SITE = "construction.site";
    static final String REMOVE = "construction.remove";
    static final int MAX_BOXES = 4096;

    private ConstructionProtocol() {}

    record Snapshot(UUID jobId, long revision, ResourceKey<Level> dimension, BlockPos origin, Rotation rotation,
                    List<AABB> occupied) implements Site {}

    static DataObject.Builder message(DataObjectCodec codec, Tag tag, String op, UUID id, long revision) {
        return tag.message(codec, op).put("job", id).put("revision", revision);
    }

    static DataObject site(DataObjectCodec codec, Tag tag, ConstructionServer.Order order, long revision) {
        var packet = message(codec, tag, SITE, order.jobId(), revision)
                .put("dimension", order.dimension().location().toString())
                .put("x", order.origin().getX()).put("y", order.origin().getY()).put("z", order.origin().getZ())
                .put("rotation", order.rotation().name()).put("count", order.occupied().size());
        for (int i = 0; i < order.occupied().size(); i++) {
            AABB box = order.occupied().get(i);
            packet.put("b" + i, codec.builder().put("x0", box.minX).put("y0", box.minY).put("z0", box.minZ)
                    .put("x1", box.maxX).put("y1", box.maxY).put("z1", box.maxZ).build());
        }
        return packet.build();
    }

    static Snapshot site(DataObject packet, UUID id, long revision) {
        var level = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(packet.getString("dimension")));
        var pos = new BlockPos(packet.getInt("x"), packet.getInt("y"), packet.getInt("z"));
        var rotation = Rotation.valueOf(packet.getString("rotation"));
        int count = packet.getInt("count");
        if (count <= 0 || count > MAX_BOXES) throw new IllegalArgumentException("占地数量无效");
        var boxes = new ArrayList<AABB>(count);
        for (int i = 0; i < count; i++) {
            var box = packet.getObject("b" + i);
            boxes.add(checked(new AABB(box.getDouble("x0"), box.getDouble("y0"), box.getDouble("z0"),
                    box.getDouble("x1"), box.getDouble("y1"), box.getDouble("z1"))));
        }
        return new Snapshot(id, revision, level, pos, rotation, List.copyOf(boxes));
    }

    static AABB checked(AABB box) {
        if (!Double.isFinite(box.getSize()) || box.getXsize() <= 0 || box.getYsize() <= 0 || box.getZsize() <= 0) {
            throw new IllegalArgumentException("工地占地无效");
        }
        return box;
    }
}
