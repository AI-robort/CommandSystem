package org.blackhuhu.commandsystem.database.chunk;

import io.netty.buffer.Unpooled;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.neoforge.network.connection.ConnectionType;
import org.blackhuhu.commandsystem.api.subsystem.chunk.ChunkInfo;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.jetbrains.annotations.ApiStatus;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/** terrain 的公共静态数据。以真实 Level 隔离逻辑端和世界，账号只引用坐标。 */
@ApiStatus.Internal
public final class TerrainWorld {
    private static final Map<Level, TerrainWorld> WORLDS = new ConcurrentHashMap<>();
    private static volatile TerrainWorld client;

    private static final class Loaded extends WeakReference<LevelChunk> {
        final ChunkPos pos;
        long revision;

        Loaded(LevelChunk chunk, ReferenceQueue<LevelChunk> released, long revision) {
            super(chunk, released);
            this.pos = chunk.getPos();
            this.revision = revision;
        }
    }
    private record View(LevelChunk chunk, FullChunkStatus level, long revision) implements ChunkInfo {}
    private record Remote(View view, ClientboundLightUpdatePacketData light) {}
    private record Watch(ChunkPos pos, long revision, FullChunkStatus level) {}

    final Level world;
    final ResourceLocation dimension;
    final ChunkTickets tickets;
    private final ReferenceQueue<LevelChunk> released = new ReferenceQueue<>();
    private final Map<ChunkPos, Loaded> loaded = new HashMap<>();
    private final Map<ChunkPos, Remote> remote = new HashMap<>();
    private final Map<DirtyMarkTransfer, Watch> readers = new WeakHashMap<>();
    private final Set<ChunkPos> changed = ConcurrentHashMap.newKeySet();
    private long revision;

    private TerrainWorld(Level level) {
        world = level;
        dimension = level.dimension().location();
        tickets = level instanceof ServerLevel server ? new ChunkTickets(server) : null;
    }

    static TerrainWorld client() { return client; }

    static TerrainWorld server(MinecraftServer server, ResourceLocation dimension) {
        var world = server.getLevel(ResourceKey.create(Registries.DIMENSION, dimension));
        return world == null ? null : WORLDS.get(world);
    }

    public static void open(Level level) {
        var index = WORLDS.computeIfAbsent(level, TerrainWorld::new);
        if (level.isClientSide) client = index;
    }

    public static void close(Level level) {
        var index = WORLDS.remove(level);
        if (index == null) return;
        if (client == index) client = null;
        if (index.tickets != null) index.tickets.close();
        var notify = new ArrayList<>(index.readers.keySet());
        index.readers.clear();
        index.remote.clear();
        index.loaded.clear();
        notify.forEach(DirtyMarkTransfer::markDirty);
    }

    /** 此时区块可能尚未升级到 FULL。这里只登记，不能在 Load 事件中重新请求世界区块。 */
    public static void load(LevelChunk chunk) {
        var index = WORLDS.get(chunk.getLevel());
        if (index != null) index.remember(chunk);
    }

    private void remember(LevelChunk chunk) {
        loaded.put(chunk.getPos(), new Loaded(chunk, released, ++revision));
    }

    public static void unload(LevelChunk chunk) {
        var index = WORLDS.get(chunk.getLevel());
        if (index == null) return;
        var current = index.loaded.get(chunk.getPos());
        if (current != null && current.get() == chunk) index.loaded.remove(chunk.getPos());
    }

    /** 光照线程也可投递坐标。实际读取和发布都在对应的游戏线程上。 */
    public static void changed(Level level, ChunkPos pos) {
        var index = WORLDS.get(level);
        if (index != null) index.changed.add(pos);
    }

    public static void tick(Level level) {
        var index = WORLDS.get(level);
        if (index == null) return;
        if (index.tickets != null) index.tickets.tick();
        // 客户端缩小视距时可能整体替换缓存。迟到的回收通知不能移除同坐标的新记录。
        for (var stale = (Loaded) index.released.poll(); stale != null; stale = (Loaded) index.released.poll())
            index.loaded.remove(stale.pos, stale);
        for (var pos : index.changed) {
            if (!index.changed.remove(pos)) continue;
            var known = index.loaded.get(pos);
            if (known != null) known.revision = ++index.revision;
        }
        var notify = new ArrayList<DirtyMarkTransfer>();
        index.readers.entrySet().removeIf(entry -> {
            var watch = entry.getValue();
            if (watch.equals(index.watch(watch.pos, index.find(watch.pos)))) return false;
            notify.add(entry.getKey());
            return true;
        });
        notify.forEach(DirtyMarkTransfer::markDirty);
    }

    private Watch watch(ChunkPos pos, ChunkInfo value) {
        return value == null ? new Watch(pos, 0, null) : new Watch(pos, value.revision(), value.level());
    }

    ChunkInfo read(ChunkPos pos, DirtyMarkTransfer dirty) {
        var value = find(pos);
        readers.put(dirty, watch(pos, value));
        return value;
    }

    static void unwatch(boolean clientSide, DirtyMarkTransfer mark) {
        for (var index : WORLDS.values())
            if (index.world.isClientSide == clientSide) index.readers.remove(mark);
    }

    /** getChunkNow 从不创建票据。也能补登记首次使用前已加载的区块和客户端缓存替换。 */
    ChunkInfo find(ChunkPos pos) {
        return find(pos, true);
    }

    /** 渲染可复用本体已有的区块。只有账号仍可见时才能取额外同步的副本。 */
    ChunkInfo find(ChunkPos pos, boolean allowRemote) {
        var actual = world.getChunkSource().getChunkNow(pos.x, pos.z);
        var known = loaded.get(pos);
        if (actual != null && actual.getPos().equals(pos) && actual.getFullStatus() != FullChunkStatus.INACCESSIBLE) {
            if (known == null || known.get() != actual) {
                remember(actual);
                known = loaded.get(pos);
            }
            var status = actual.getFullStatus();
            if (world instanceof ServerLevel server && status != FullChunkStatus.FULL) {
                // 票据等级先于对应的区块任务生效。就绪结果必须反映本刻真正可用的等级。
                if (!server.getChunkSource().isPositionTicking(pos.toLong())) status = FullChunkStatus.FULL;
                else if (status == FullChunkStatus.ENTITY_TICKING && !server.isPositionEntityTicking(pos.getWorldPosition()))
                    status = FullChunkStatus.BLOCK_TICKING;
            }
            return new View(actual, status, known.revision);
        }
        if (known != null && (world.isClientSide || known.get() == null)) loaded.remove(pos);
        var extra = allowRemote ? remote.get(pos) : null;
        return extra == null ? null : extra.view;
    }

    /** 复用游戏的区段、地表高度图和光照编码。远处同步不移动原版玩家收块中心。 */
    byte[] packet(ChunkInfo info) {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), world.registryAccess(), ConnectionType.NEOFORGE);
        try {
            var packet = new ClientboundLevelChunkWithLightPacket(info.chunk(), world.getLightEngine(), null, null);
            ClientboundLevelChunkWithLightPacket.STREAM_CODEC.encode(buffer, packet);
            byte[] bytes = new byte[buffer.readableBytes()];
            buffer.readBytes(bytes);
            return bytes;
        } finally { buffer.release(); }
    }

    void receive(ChunkPos pos, byte[] bytes) {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(bytes), world.registryAccess(), ConnectionType.NEOFORGE);
        try {
            var packet = ClientboundLevelChunkWithLightPacket.STREAM_CODEC.decode(buffer);
            if (packet.getX() != pos.x || packet.getZ() != pos.z || buffer.isReadable())
                throw new IllegalArgumentException("区块快照位置不符");
            var data = packet.getChunkData();
            var chunk = new LevelChunk(world, pos);
            var sections = data.getReadBuffer();
            try {
                // 独立地形副本不向原版世界注册第二套方块实体和 tick。
                chunk.replaceWithPacketData(sections, data.getHeightmaps(), ignored -> {});
            } finally { sections.release(); }
            remote.put(pos, new Remote(new View(chunk, FullChunkStatus.FULL, ++revision), packet.getLightData()));
        } finally { buffer.release(); }
    }

    void forget(ChunkPos pos) { remote.remove(pos); }
    void clearRemote() { remote.clear(); }

    /** 原版视距内沿用世界光照。只给同一个远处区块副本配套的光照，不能串用旧包。 */
    ClientboundLightUpdatePacketData remoteLight(LevelChunk chunk) {
        var entry = remote.get(chunk.getPos());
        return entry != null && entry.view.chunk() == chunk ? entry.light : null;
    }
}
