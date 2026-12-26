package org.blackhuhu.commandsystem.database.chunk;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.EmptyLevelChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.subsystem.chunk.ChunkInfo;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.jetbrains.annotations.ApiStatus;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/** 供客户端区段编译使用的快照。在主线程合并本体已收区块和当前账号获准的补充地形。 */
@ApiStatus.Internal
public final class TerrainFrame {
    private record Column(LevelChunk chunk, long revision, Light light) {}

    private final Level world;
    private final EmptyLevelChunk empty;
    private final Long2ObjectOpenHashMap<Column> columns;

    private TerrainFrame(Level world, EmptyLevelChunk empty, Long2ObjectOpenHashMap<Column> columns) {
        this.world = world;
        this.empty = empty;
        this.columns = columns;
    }

    public static CompletionStage<Source> open() {
        var table = ClientManager.getInstance().getPlayerAccount();
        return table.getDataNode(ChunkInfo.HANDLE).thenApply(node -> new Source(table, node));
    }

    /** 由一次观察持有。区段任务只取得已冻结的帧，不持有账号表、节点或网络连接。 */
    public static final class Source {
        private final DataTable table;
        private final DataNode node;
        private final List<ChunkKey> window = new ArrayList<>();
        private ChunkTrackingView view;
        private TerrainFrame previous;

        private Source(DataTable table, DataNode node) {
            this.table = table;
            this.node = node;
        }

        public TerrainFrame capture(Level level, ChunkPos center, int distance) {
            var index = TerrainWorld.client();
            if (index == null || index.world != level || !table.owns(node)) return null;
            var authorized = TerrainStorage.mirror(node).visible;
            var old = previous;
            if (old == null || old.world != level) {
                var biome = level.registryAccess().registryOrThrow(Registries.BIOME).getHolderOrThrow(Biomes.PLAINS);
                old = new TerrainFrame(level, new EmptyLevelChunk(level, center, biome), new Long2ObjectOpenHashMap<>());
            }
            var nextView = ChunkTrackingView.of(center, distance);
            if (!nextView.equals(view) || previous == null || previous.world != level) {
                window.clear();
                nextView.forEach(pos -> window.add(new ChunkKey(index.dimension, pos)));
                view = nextView;
            }
            var next = new Long2ObjectOpenHashMap<Column>(window.size());
            boolean changed = false;
            for (var key : window) {
                var info = index.find(key.pos(), authorized.contains(key));
                if (info == null) continue;
                long pos = key.pos().toLong();
                var column = old.columns.get(pos);
                if (column == null || column.revision != info.revision() || column.chunk != info.chunk()) {
                    var raw = index.remoteLight(info.chunk());
                    column = new Column(info.chunk(), info.revision(), raw == null ? null : new Light(raw, level));
                    changed = true;
                }
                next.put(pos, column);
            }
            previous = changed || next.size() != old.columns.size() ? new TerrainFrame(level, old.empty, next) : old;
            return previous;
        }
    }

    public boolean belongsTo(Level level) { return world == level; }
    public boolean contains(int x, int z) { return columns.containsKey(ChunkPos.asLong(x, z)); }

    /** 仅客户端主线程建立渲染候选区段时使用。调用方不能对获得的区块作修改。 */
    public void forEachChunk(Consumer<LevelChunk> visitor) {
        for (var column : columns.values()) visitor.accept(column.chunk);
    }

    /** 仅在主线程创建 RenderChunk 的区段副本时取用。看不到的邻块一律按空气处理。 */
    public LevelChunk chunk(int x, int z) {
        var column = columns.get(ChunkPos.asLong(x, z));
        return column == null ? empty : column.chunk;
    }

    public void changesSince(TerrainFrame prior, Consumer<ChunkPos> changed) {
        if (this == prior || prior == null) return;
        columns.long2ObjectEntrySet().fastForEach(entry -> {
            if (entry.getValue() != prior.columns.get(entry.getLongKey()))
                changed.accept(entry.getValue().chunk.getPos());
        });
        prior.columns.long2ObjectEntrySet().fastForEach(entry -> {
            if (!columns.containsKey(entry.getLongKey())) changed.accept(entry.getValue().chunk.getPos());
        });
    }

    /** 原版列交回原版光照引擎；远处列直接读取配套的完整区块光照包。 */
    public int brightness(LightLayer layer, BlockPos pos) {
        var column = columns.get(ChunkPos.asLong(pos));
        if (column == null) return layer == LightLayer.SKY && world.dimensionType().hasSkyLight() ? 15 : 0;
        return column.light == null ? world.getBrightness(layer, pos) : column.light.value(layer, pos);
    }

    public int tint(BlockPos pos, ColorResolver resolver) {
        var column = columns.get(ChunkPos.asLong(pos));
        if (column == null || column.light == null) return world.getBlockTint(pos, resolver);
        var biome = column.chunk.getNoiseBiome(QuartPos.fromBlock(pos.getX()), QuartPos.fromBlock(pos.getY()),
                QuartPos.fromBlock(pos.getZ()));
        return resolver.getColor(biome.value(), pos.getX(), pos.getZ());
    }

    /** 光照包的索引包含世界上下方各一层。空层和没有发送的层具有不同的天光语义。 */
    private static final class Light {
        private static final DataLayer DARK = new DataLayer();
        private final int bottom;
        private final DataLayer[] sky, block;

        Light(ClientboundLightUpdatePacketData data, Level level) {
            var engine = level.getLightEngine();
            bottom = engine.getMinLightSection();
            int count = engine.getLightSectionCount();
            sky = level.dimensionType().hasSkyLight() ? decode(count, data.getSkyYMask(), data.getEmptySkyYMask(),
                    data.getSkyUpdates()) : null;
            block = decode(count, data.getBlockYMask(), data.getEmptyBlockYMask(), data.getBlockUpdates());
        }

        private static DataLayer[] decode(int count, BitSet mask, BitSet empty, List<byte[]> data) {
            var layers = new DataLayer[count];
            int next = 0;
            for (int i = 0; i < count; i++) {
                if (mask.get(i)) layers[i] = new DataLayer(data.get(next++));
                else if (empty.get(i)) layers[i] = DARK;
            }
            return layers;
        }

        int value(LightLayer layer, BlockPos pos) {
            var layers = layer == LightLayer.SKY ? sky : block;
            if (layers == null) return 0;
            int index = (pos.getY() >> 4) - bottom;
            int offset = pos.getY() & 15;
            if (layer == LightLayer.SKY) {
                index = Math.max(0, index);
                while (index < layers.length && layers[index] == null) {
                    index++;
                    offset = 0;
                }
                if (index >= layers.length) return 15;
            }
            if (index < 0 || index >= layers.length || layers[index] == null) return 0;
            return layers[index].get(pos.getX() & 15, offset, pos.getZ() & 15);
        }
    }
}
