package org.blackhuhu.commandsystem.auto_register.database;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.terrain.TerrainView;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;

/** 每个账号按需装入。观察只引用原版区块，既不持有区块票据，也不复制高度图。 */
@Version("1.0.0")
@RegisterDatabase(key = TerrainView.KEY, side = Side.SERVER)
public final class TerrainStore implements TerrainView {
    private volatile long generation;

    @Override public Observation observe(ServerPlayer player) {
        if (!player.server.isSameThread() || player.connection == null || !player.connection.isAcceptingMessages()
                || player.server.getPlayerList().getPlayer(player.getUUID()) != player)
            throw new IllegalStateException("地形观察需要服务端主线程上的在线玩家");
        var database = DatabaseNetwork.server(player.server);
        var account = database.accountTag(player.getUUID());
        if (account == null || database.forPlayer(player.getUUID()).get(KEY, TerrainView.class).orElse(null) != this)
            throw new SecurityException("地形存储与当前账号不匹配");

        var level = player.serverLevel();
        var connection = player.connection;
        long epoch = generation;
        return new Observation() {
            private Map<Long, WeakReference<LevelChunk>> visible = Map.of();
            private boolean closed;

            private LevelChunk sent(ChunkPos pos) {
                if (!player.getChunkTrackingView().contains(pos) || connection.chunkSender.isPending(pos.toLong()))
                    return null;
                return level.getChunkSource().chunkMap.getChunkToSend(pos.toLong());
            }

            @Override public boolean request(ChunkPos center) {
                if (isClosed()) throw new IllegalStateException("地形观察已失效");
                Map<Long, WeakReference<LevelChunk>> next = new HashMap<>(16);
                for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++) {
                    var pos = new ChunkPos(center.x + x, center.z + z);
                    var chunk = sent(pos);
                    if (chunk == null) return false;
                    next.put(pos.toLong(), new WeakReference<>(chunk));
                }
                visible = next;
                return true;
            }

            @Override public OptionalInt surfaceY(int x, int z) {
                if (isClosed()) return OptionalInt.empty();
                var pos = new ChunkPos(x >> 4, z >> 4);
                var ref = visible.get(pos.toLong());
                var chunk = ref == null ? null : ref.get();
                if (chunk == null || sent(pos) != chunk) return OptionalInt.empty();
                int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
                return top < level.getMinBuildHeight() ? OptionalInt.empty() : OptionalInt.of(top + 1);
            }

            @Override public boolean isClosed() {
                if (!player.server.isSameThread()) throw new IllegalStateException("地形观察仅限服务端主线程");
                if (!closed && (epoch != generation || player.isRemoved() || player.level() != level
                        || player.connection != connection || !connection.isAcceptingMessages()
                        || !account.equals(database.accountTag(player.getUUID())))) close();
                return closed;
            }

            @Override public void close() {
                closed = true;
                visible = Map.of();
            }
        };
    }

    @Override public void init(DataObject initial) {}
    @Override public void saveOnRelease() { generation++; }
    @Override public boolean has(String key, Class<?> type, Class<?>... also) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... also) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
}
