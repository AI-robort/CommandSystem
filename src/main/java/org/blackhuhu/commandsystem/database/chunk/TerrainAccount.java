package org.blackhuhu.commandsystem.database.chunk;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.world.level.ChunkPos;
import org.blackhuhu.commandsystem.api.database.storage.StartupPlan;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.subsystem.chunk.ChunkInfo;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** 仅由服务端账号节点持有。持久请求和当前世界已兑现的票据分开，关服撤票但保留快照。 */
final class TerrainAccount {
    private static final String ORDERS = "orders";
    /** 一次提交一个完整的账号视图。来源重叠时视野取并集，同一玩家只需满足一项同步请求。 */
    private record Plan(Map<String, ChunkOrder> entries, Set<ChunkKey> visible,
                        Map<UUID, Map<ChunkKey, FullChunkStatus>> targets) {
        static Plan build(Map<String, ChunkOrder> orders) {
            var visible = new LinkedHashSet<ChunkKey>();
            var targets = new LinkedHashMap<UUID, Map<ChunkKey, FullChunkStatus>>();
            for (var order : orders.values()) {
                if (!order.visible() && !order.sync()) continue;
                for (var pos : order.chunks()) {
                    var cell = new ChunkKey(order.dimension(), pos);
                    if (order.visible()) visible.add(cell);
                    if (order.sync()) targets.computeIfAbsent(order.recipient(), ignored -> new LinkedHashMap<>())
                            .merge(cell, order.level(), (a, b) -> a.isOrAfter(b) ? b : a);
                }
            }
            // 可见坐标包含维度和两个整数。一次同步必须能完整编码这张表。
            if (visible.size() > (DataObjectTypeRegister.shared().limits().elements() - 32) / 4)
                throw new IllegalArgumentException("可见范围超过协议容量");
            return new Plan(Map.copyOf(orders), Set.copyOf(visible), targets);
        }
    }

    private final MinecraftServer server;
    private final DataNode root;
    private final StartupPlan startup;
    private final DataNode schedule;
    private Plan applied = new Plan(Map.of(), Set.of(), Map.of());
    private boolean stopped;
    long revision;

    // 只有本账号的受信任主线程业务和同步连接访问以下派生值。
    final Map<UUID, Set<ChunkKey>> sent = new LinkedHashMap<>();
    Set<ChunkKey> visible() { return applied.visible; }
    Map<ChunkKey, FullChunkStatus> targets(UUID player) { return applied.targets.getOrDefault(player, Map.of()); }

    TerrainAccount(MinecraftServer server, DataNode node) {
        this.server = server;
        root = node;
        var system = ServerAccountManager.getInstance().getSystemAccount();
        startup = (StartupPlan) system.getDataStorage(StartupPlan.KEY).toCompletableFuture().join();
        schedule = system.getDataNode(StartupPlan.KEY).toCompletableFuture().join();
        var orders = new LinkedHashMap<String, ChunkOrder>();
        for (String key : node.childKeys())
            node.get(key).ifPresent(data -> orders.put(key, ChunkOrder.restore(key, data)));
        node.putLocal(ORDERS, Plan.build(orders));
    }

    private static Plan plan(DataNode node) {
        return node.local(ORDERS).orElseThrow().toJava(Plan.class);
    }

    /** 先暂存节点。失效、版本冲突和业务错误均不会发布票据或改动恢复清单。 */
    DataObject change(AccountTable call, DataNode node, String key, DataObject input, UUID player) {
        var current = plan(node).entries;
        var old = current.get(key);
        ChunkOrder next = null;
        if (input != null) {
            next = ChunkOrder.parse(key, input, player, old == null ? 1 : old.version());
            var world = TerrainWorld.server(server, next.dimension());
            if (world == null || !next.chunks().stream().allMatch(world.world.getWorldBorder()::isWithinBounds))
                throw new IllegalArgumentException("维度不存在或区块越界");
            if (next.equals(old)) return status(key, old);
            if (old != null) next = next.nextVersion();
        } else if (old == null) {
            return ChunkOrder.object(Map.of("key", key, "released", false));
        }
        var updated = new LinkedHashMap<>(current);
        if (next == null) {
            updated.remove(key);
            node.remove(key);
        } else {
            updated.put(key, next);
            node.put(key, next.snapshot());
        }
        node.putLocal(ORDERS, Plan.build(updated));
        call.afterCall(success -> {
            if (success) server.execute(this::reconcile);
        });
        return next == null ? ChunkOrder.object(Map.of("key", key, "released", true))
                : ChunkOrder.object(Map.of("key", key, "active", true, "version", next.version()));
    }

    /** 由启动清单或成功提交的操作触发，始终读取当前已提交版本。 */
    void reconcile() {
        if (stopped) return;
        var next = plan(root);
        if (applied == next) return;
        if (next.entries.isEmpty()) startup.remove(schedule, root.getAccount(), ChunkInfo.HANDLE);
        else if (applied.entries.isEmpty()) startup.require(schedule, root.getAccount(), ChunkInfo.HANDLE);
        apply(next);
    }

    private void apply(Plan next) {
        var keys = new LinkedHashSet<>(applied.entries.keySet());
        keys.addAll(next.entries.keySet());
        for (String key : keys) adjust(applied.entries.get(key), next.entries.get(key));
        if (!applied.visible.equals(next.visible)) revision++;
        applied = next;
    }

    private void adjust(ChunkOrder old, ChunkOrder next) {
        if (old != null && !old.force()) old = null;
        if (next != null && !next.force()) next = null;
        if (old == next) return;
        var before = old == null ? null : TerrainWorld.server(server, old.dimension());
        var after = next == null ? null : TerrainWorld.server(server, next.dimension());
        if (before != null) {
            for (ChunkPos pos : old.chunks()) {
                var replacement = before == after && next.chunks().contains(pos) ? next.level() : null;
                before.tickets.change(pos, old.level(), replacement);
            }
        }
        if (after != null) {
            for (ChunkPos pos : next.chunks())
                if (before != after || !old.chunks().contains(pos)) after.tickets.change(pos, null, next.level());
        }
    }

    DataObject status(DataNode node, String key) { return status(key, plan(node).entries.get(key)); }

    private DataObject status(String key, ChunkOrder order) {
        if (order == null) return ChunkOrder.object(Map.of("key", key, "active", false));
        var ready = new ArrayList<Map<String, Object>>();
        var delivered = new ArrayList<Map<String, Object>>();
        var world = TerrainWorld.server(server, order.dimension());
        if (world != null) for (var pos : order.chunks()) {
            var info = world.find(pos);
            if (info == null || !info.level().isOrAfter(order.level())) continue;
            ready.add(ChunkOrder.coords(pos));
            var cell = new ChunkKey(order.dimension(), pos);
            if (order.sync() && visible().contains(cell) && sent.getOrDefault(order.recipient(), Set.of()).contains(cell))
                delivered.add(ChunkOrder.coords(pos));
        }
        var data = order.snapshot().without("recipient");
        data.put(ChunkOrder.object(Map.of("key", key, "active", true, "ready", ready, "sent", delivered)).values());
        return data;
    }

    CompletionStage<Void> stop() {
        return CompletableFuture.runAsync(() -> {
            stopped = true;
            apply(new Plan(Map.of(), Set.of(), Map.of()));
            sent.clear();
        }, server);
    }
}
