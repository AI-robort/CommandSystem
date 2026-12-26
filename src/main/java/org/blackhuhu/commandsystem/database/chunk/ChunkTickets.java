package org.blackhuhu.commandsystem.database.chunk;

import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;

import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;

/** 每个 ServerLevel 一份计数。世界数据只保存账号请求，Minecraft 只保留本轮运行的区域票。 */
final class ChunkTickets {
    private static final int LOADS_PER_TICK = 16;
    private static final TicketType<ChunkPos> TYPE = TicketType.create("commandsystem:terrain",
            Comparator.comparingLong(ChunkPos::toLong));
    private final ServerLevel world;
    private final Map<ChunkPos, EnumMap<FullChunkStatus, Integer>> uses = new HashMap<>();
    private final LinkedHashSet<ChunkPos> pending = new LinkedHashSet<>();
    private int ticking;

    ChunkTickets(ServerLevel world) { this.world = world; }

    private static FullChunkStatus highest(EnumMap<FullChunkStatus, Integer> levels) {
        if (levels.containsKey(FullChunkStatus.ENTITY_TICKING)) return FullChunkStatus.ENTITY_TICKING;
        if (levels.containsKey(FullChunkStatus.BLOCK_TICKING)) return FullChunkStatus.BLOCK_TICKING;
        return levels.containsKey(FullChunkStatus.FULL) ? FullChunkStatus.FULL : null;
    }

    void change(ChunkPos pos, FullChunkStatus remove, FullChunkStatus add) {
        if (remove == add) return;
        var levels = uses.computeIfAbsent(pos, unused -> new EnumMap<>(FullChunkStatus.class));
        var before = highest(levels);
        if (remove != null) levels.computeIfPresent(remove, (unused, n) -> n == 1 ? null : n - 1);
        if (add != null) levels.merge(add, 1, Integer::sum);
        var after = highest(levels);
        if (levels.isEmpty()) uses.remove(pos);
        // 首次申请分批交给世界。等待期间被替换或撤销的请求不能留下旧票。
        if (after == null && pending.remove(pos)) return;
        if (before == after || pending.contains(pos)) return;
        if (before == null) {
            pending.add(pos);
            return;
        }
        set(pos, before, false);
        if (after != null) set(pos, after, true);
    }

    private void set(ChunkPos pos, FullChunkStatus status, boolean add) {
        int distance = ChunkLevel.byStatus(FullChunkStatus.FULL) - ChunkLevel.byStatus(status);
        boolean ticks = status != FullChunkStatus.FULL;
        if (add) world.getChunkSource().addRegionTicket(TYPE, pos, distance, pos, ticks);
        else world.getChunkSource().removeRegionTicket(TYPE, pos, distance, pos, ticks);
        if (ticks) ticking += add ? 1 : -1;
    }

    void tick() {
        for (int i = 0; i < LOADS_PER_TICK && !pending.isEmpty(); i++) {
            var pos = pending.removeFirst();
            set(pos, highest(uses.get(pos)), true);
        }
        // 普通区域票没有登记进原版持久强加载表。没有玩家时仍须避免世界停止实体更新。
        if (ticking > 0) world.resetEmptyTime();
    }

    void close() {
        pending.forEach(uses::remove);
        pending.clear();
        uses.forEach((pos, levels) -> set(pos, highest(levels), false));
        uses.clear();
    }
}
