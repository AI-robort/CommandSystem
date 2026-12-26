package org.blackhuhu.commandsystem.database.chunk;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.subsystem.chunk.ChunkInfo;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.jetbrains.annotations.ApiStatus;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.Predicate;

/** 复用数据库通道的连接标识、绑定代次、顺序和分包。仅服务端发送，不接收客户端提交的视野。 */
@ApiStatus.Internal
public final class TerrainStream {
    private static final System.Logger LOG = System.getLogger(TerrainStream.class.getName());
    private TerrainStream() {}

    /** 每个连接独立记录上一次实际交付的版本。同一账号可以有多个不同的收块范围。 */
    public static final class Server {
        private static final int SNAPSHOTS_PER_TICK = 4;
        private final UUID player;
        private final MinecraftServer server;
        private final Predicate<DataObject> send;
        private final Map<ChunkKey, Long> delivered = new HashMap<>();
        private final LinkedHashSet<ChunkKey> pending = new LinkedHashSet<>();
        private final DataTable owner;
        private final CompletableFuture<DataNode> loading;
        private TerrainAccount current;
        private ServerLevel previous;
        private long published = -1;

        public Server(UUID player, MinecraftServer server, Predicate<DataObject> send) {
            this.player = player;
            this.server = server;
            this.send = send;
            var manager = ServerAccountManager.getInstance();
            owner = manager.getDataTable(manager.getAccountUuid(() -> player));
            loading = owner.getDataNode(ChunkInfo.HANDLE).toCompletableFuture();
        }

        public void tick() {
            if (!loading.isDone() || loading.isCompletedExceptionally()) return;
            var node = loading.getNow(null);
            if (!owner.owns(node)) return;
            var user = server.getPlayerList().getPlayer(player);
            if (user == null || !user.connection.getConnection().isConnected()) return;
            if (current == null) {
                current = TerrainStorage.account(node);
                current.sent.put(player, delivered.keySet());
            }
            var level = user.serverLevel();
            if (level != previous) {
                delivered.clear();
                pending.clear();
                previous = level;
                if (current.visible().isEmpty() && published < 0) published = current.revision;
            }
            if (published != current.revision) {
                if (!send.test(ChunkKey.list(current.visible()))) return;
                published = current.revision;
            }
            var targets = current.targets(player);
            if (targets.isEmpty() && delivered.isEmpty() && pending.isEmpty()) return;
            var world = TerrainWorld.server(server, level.dimension().location());
            if (world == null) return;

            pending.removeIf(key -> !targets.containsKey(key));
            var old = delivered.entrySet().iterator();
            while (old.hasNext()) {
                var entry = old.next();
                if (!targets.containsKey(entry.getKey()) && drop(entry.getKey(), entry.getValue())) old.remove();
            }

            // 正常视距使用游戏原有发块。超出玩家本体视距时，分批发送独立的地形快照。
            for (var entry : targets.entrySet()) {
                var key = entry.getKey();
                var info = eligible(world, key, entry.getValue());
                var sent = delivered.get(key);
                if (info == null) {
                    pending.remove(key);
                    if (sent != null && drop(key, sent)) delivered.remove(key);
                } else if (user.getChunkTrackingView().contains(key.pos())) {
                    pending.remove(key);
                    if (user.connection.chunkSender.isPending(key.pos().toLong())) continue;
                    if (sent != null && !drop(key, sent)) continue;
                    delivered.put(key, 0L);
                } else if (sent == null || sent != info.revision()) {
                    pending.add(key);
                }
            }

            // 更新按先后排队，持续变化的区域不能饿死后面的首次同步。待发送项只保留坐标。
            int budget = Math.min(pending.size(), SNAPSHOTS_PER_TICK);
            for (int i = 0; i < budget; i++) {
                var key = pending.removeFirst();
                var info = eligible(world, key, targets.get(key));
                if (info == null) continue;
                try {
                    var data = ChunkOrder.object(key.fields());
                    data.put("packet", world.packet(info));
                    if (send.test(data)) delivered.put(key, info.revision());
                } catch (RuntimeException invalid) {
                    LOG.log(System.Logger.Level.WARNING, "无法编码地形区块 " + key, invalid);
                }
            }
        }

        private boolean drop(ChunkKey key, long revision) {
            return revision == 0 || send.test(ChunkOrder.object(key.fields()));
        }

        private ChunkInfo eligible(TerrainWorld world, ChunkKey key, FullChunkStatus minimum) {
            if (minimum == null || !world.dimension.equals(key.dimension()) || !current.visible().contains(key)) return null;
            var info = world.find(key.pos());
            return info != null && info.level().isOrAfter(minimum) ? info : null;
        }

        public void close() {
            if (current != null) current.sent.remove(player);
            pending.clear();
            delivered.clear();
        }
    }

    /** 消息在数据库握手后才可进入。节点懒加载期间也按原有顺序处理不同区块和撤回。 */
    public static final class Client {
        private final Executor main;
        private CompletionStage<TerrainStorage.ClientView> incoming;
        private TerrainStorage.ClientView active;
        private boolean closed;

        public Client(Executor main) { this.main = main; }

        public void receive(DataObject data) {
            if (closed) return;
            if (incoming == null) {
                incoming = ClientManager.getInstance().getPlayerAccount().getDataNode(ChunkInfo.HANDLE)
                        .thenApply(TerrainStorage::mirror);
            }
            incoming = incoming.thenApplyAsync(view -> {
                if (closed) return view;
                active = view;
                try {
                    if (data.get("chunks").isPresent()) {
                        view.replace(ChunkKey.parse(data));
                    } else {
                        var key = ChunkKey.read(data);
                        var world = TerrainWorld.client();
                        if (world == null || !world.dimension.equals(key.dimension())) return view;
                        var packet = data.get("packet");
                        if (packet.isEmpty() || !view.visible.contains(key)) world.forget(key.pos());
                        else world.receive(key.pos(), packet.get().toJava(byte[].class));
                    }
                } catch (RuntimeException malformed) {
                    LOG.log(System.Logger.Level.WARNING, "丢弃无效地形消息", malformed);
                }
                return view;
            }, main);
        }

        public void close() {
            closed = true;
            if (active != null) active.replace(Set.of());
            var world = TerrainWorld.client();
            if (world != null) world.clearRemote();
        }
    }
}
