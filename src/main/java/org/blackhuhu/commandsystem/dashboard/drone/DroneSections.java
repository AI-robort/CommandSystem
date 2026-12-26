package org.blackhuhu.commandsystem.dashboard.drone;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.blackhuhu.commandsystem.database.chunk.TerrainFrame;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/** 按真实区段坐标保留已编译的网格。相机转动只更新可见列表，撤票或卸载时才归还对应的槽。 */
final class DroneSections {
    private static final int BUILDS_PER_FRAME = 12;
    private static final int MAX_QUEUE = 48;
    private record Tile(long key, AABB bounds, boolean surface) {
        double distance(Vec3 eye) {
            return eye.distanceToSqr(bounds.minX + 8, bounds.minY + 8, bounds.minZ + 8);
        }
    }

    private final Long2ObjectOpenHashMap<List<Tile>> columns = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<RenderSection> slots = new Long2ObjectOpenHashMap<>();
    private final ArrayDeque<RenderSection> free = new ArrayDeque<>();
    private final List<RenderSection> extra = new ArrayList<>();
    private final List<Tile> surface = new ArrayList<>();
    private final List<Tile> interior = new ArrayList<>();
    private ViewArea area;
    private TerrainFrame compiled;
    private Vec3 eye;

    void clear() {
        // 原版池由 ViewArea 释放。只销毁低视距下不足时自行补的槽。
        extra.forEach(RenderSection::releaseBuffers);
        extra.clear();
        columns.clear();
        free.clear();
        slots.clear();
        surface.clear();
        interior.clear();
        area = null;
        compiled = null;
    }

    void dirty(int x, int y, int z, boolean player) {
        var section = slots.get(SectionPos.asLong(x, y, z));
        if (section != null) section.setDirty(player);
    }

    private void index(LevelChunk chunk) {
        var pos = chunk.getPos();
        var tiles = new ArrayList<Tile>();
        int top = chunk.getHighestFilledSectionIndex();
        for (int i = top; i >= 0; i--) {
            int sy = chunk.getSectionYFromSectionIndex(i);
            if (chunk.isSectionEmpty(sy)) continue;
            int x = pos.getMinBlockX(), y = sy * 16, z = pos.getMinBlockZ();
            var bounds = new AABB(x, y, z, x + 16, y + 16, z + 16);
            tiles.add(new Tile(SectionPos.asLong(pos.x, sy, pos.z), bounds, i >= top - 1));
        }
        columns.put(pos.toLong(), tiles);
    }

    private void update(TerrainFrame terrain) {
        if (compiled == null) terrain.forEachChunk(this::index);
        else if (compiled != terrain) {
            terrain.changesSince(compiled, pos -> {
                var remaining = terrain.contains(pos.x, pos.z) ? terrain.chunk(pos.x, pos.z) : null;
                var old = columns.remove(pos.toLong());
                if (old != null) for (var tile : old) {
                    if (remaining != null && !remaining.isSectionEmpty(SectionPos.y(tile.key))) continue;
                    var section = slots.remove(tile.key);
                    if (section != null) free.addFirst(section);
                }
                if (remaining != null) index(remaining);
                ChunkPos.rangeClosed(pos, 1).forEach(neighbor -> {
                    var tiles = columns.get(neighbor.toLong());
                    if (tiles == null) return;
                    for (var tile : tiles) {
                        var section = slots.get(tile.key);
                        if (section != null) section.setDirty(false);
                    }
                });
            });
        }
        compiled = terrain;
    }

    void select(TerrainFrame terrain, Vec3 eye, Frustum frustum, ViewArea view,
                ObjectArrayList<RenderSection> visible) {
        if (area != view) {
            clear();
            area = view;
            Collections.addAll(free, view.sections);
        }
        update(terrain);
        this.eye = eye;
        visible.clear();
        surface.clear();
        interior.clear();
        for (var tiles : columns.values()) for (var tile : tiles) {
            double distance = tile.distance(eye);
            boolean inView = frustum.isVisible(tile.bounds);
            // 提前准备附近各朝向的地表，后台补齐其余区段，只有视锥内的网格进入绘制列表。
            if (!inView && !(tile.surface && distance <= 96 * 96)) continue;
            var existing = slots.get(tile.key);
            if (existing != null && inView) visible.add(existing);
            if (existing == null || existing.isDirty())
                (tile.surface || distance < 32 * 32 ? surface : interior).add(tile);
        }
        visible.sort(Comparator.comparingDouble(section -> {
            var box = section.getBoundingBox();
            return eye.distanceToSqr(box.minX + 8, box.minY + 8, box.minZ + 8);
        }));
    }

    /** 继续使用原版编译线程和上传队列，避免一次转身同步创建全部区段快照。 */
    void compile(SectionRenderDispatcher dispatcher) {
        dispatcher.uploadAllPendingUploads();
        int budget = Math.min(BUILDS_PER_FRAME, MAX_QUEUE - dispatcher.getToBatchCount());
        if (budget <= 0 || surface.isEmpty() && interior.isEmpty()) return;
        var cache = new RenderRegionCache();
        budget = submit(surface, dispatcher, cache, budget);
        if (budget > 0) submit(interior, dispatcher, cache, budget);
    }

    private int submit(List<Tile> tiles, SectionRenderDispatcher dispatcher, RenderRegionCache cache, int budget) {
        if (tiles.size() > budget) tiles.sort(Comparator.comparingDouble(tile -> tile.distance(eye)));
        for (var tile : tiles) {
            var section = slots.get(tile.key);
            if (section == null) {
                int x = SectionPos.x(tile.key) * 16, y = SectionPos.y(tile.key) * 16, z = SectionPos.z(tile.key) * 16;
                section = free.pollFirst();
                if (section == null) {
                    section = dispatcher.new RenderSection(area.sections.length + extra.size(), x, y, z);
                    extra.add(section);
                } else section.setOrigin(x, y, z);
                slots.put(tile.key, section);
            }
            section.rebuildSectionAsync(dispatcher, cache);
            section.setNotDirty();
            if (--budget == 0) break;
        }
        return budget;
    }
}
