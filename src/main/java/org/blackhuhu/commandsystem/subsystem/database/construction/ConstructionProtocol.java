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
import org.blackhuhu.commandsystem.api.database.construction.ConstructionView.Shell;
import org.blackhuhu.commandsystem.api.database.construction.ConstructionView.Site;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker.Asset;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker.Format;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.Tag;
import org.blackhuhu.commandsystem.subsystem.database.control_pack.RenderProducts;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 数据库通道负责分块和重组。补传只引用本连接的工地和修订号，不接受包名、路径或哈希查询。 */
final class ConstructionProtocol {
    static final String SITE = "construction.site";
    static final String REMOVE = "construction.remove";
    static final String REQUEST = "construction.request";
    static final String CONTENT = "construction.content";
    static final int MAX_BOXES = 4096;

    private ConstructionProtocol() {}

    record Snapshot(UUID jobId, long revision, ResourceKey<Level> dimension, BlockPos origin, Rotation rotation,
                    List<AABB> occupied, Optional<Asset> asset, Optional<Shell> shell) implements Site {
        Snapshot with(Shell value) {
            return new Snapshot(jobId, revision, dimension, origin, rotation, occupied, asset, Optional.of(value));
        }
    }

    static DataObject.Builder message(DataObjectCodec codec, Tag tag, String op, UUID id, long revision) {
        return tag.message(codec, op).put("job", id).put("revision", revision);
    }

    static DataObject site(DataObjectCodec codec, Tag tag, ConstructionServer.Order order, long revision, Asset asset) {
        var packet = message(codec, tag, SITE, order.jobId(), revision)
                .put("dimension", order.dimension().location().toString())
                .put("x", order.origin().getX()).put("y", order.origin().getY()).put("z", order.origin().getZ())
                .put("rotation", order.rotation().name()).put("count", order.occupied().size());
        for (int i = 0; i < order.occupied().size(); i++) {
            AABB box = order.occupied().get(i);
            packet.put("b" + i, codec.builder().put("x0", box.minX).put("y0", box.minY).put("z0", box.minZ)
                    .put("x1", box.maxX).put("y1", box.maxY).put("z1", box.maxZ).build());
        }
        if (asset != null) {
            packet.put("type", asset.format().type()).put("version", asset.format().version())
                    .put("hash", asset.sha256()).put("size", asset.sizeBytes());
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
        Asset asset = null;
        if (packet.values().containsKey("type")) {
            var format = new Format(packet.getString("type"), packet.getInt("version"));
            asset = new Asset(format, packet.getString("hash"), packet.getLong("size"));
            if (format.type().isBlank() || format.version() <= 0 || asset.sizeBytes() < 0
                    || asset.sizeBytes() > RenderProducts.MAX_BYTES || !asset.sha256().matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("建筑外观引用无效");
            }
        }
        return new Snapshot(id, revision, level, pos, rotation, List.copyOf(boxes), Optional.ofNullable(asset), Optional.empty());
    }

    static AABB checked(AABB box) {
        if (!Double.isFinite(box.getSize()) || box.getXsize() <= 0 || box.getYsize() <= 0 || box.getZsize() <= 0) {
            throw new IllegalArgumentException("工地占地无效");
        }
        return box;
    }
}
