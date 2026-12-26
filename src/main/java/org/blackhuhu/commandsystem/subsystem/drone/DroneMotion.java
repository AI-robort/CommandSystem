package org.blackhuhu.commandsystem.subsystem.drone;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/** 客户端临时移动计划。移动和渲染不等待区块同步。 */
final class DroneMotion {
    private Vec3 origin;
    private Vec3 target;
    private double duration, elapsed;
    private long previous;

    boolean idle() { return target == null; }

    boolean move(Level level, Vec3 start, Vec3 delta, long millis) {
        if (millis <= 0) return false;
        var next = (target == null ? start : target).add(delta);
        if (!Double.isFinite(next.x) || !Double.isFinite(next.y) || !Double.isFinite(next.z)
                || !Level.isInSpawnableBounds(BlockPos.containing(next))
                || !ChunkPos.rangeClosed(chunk(next), 1).allMatch(level.getWorldBorder()::isWithinBounds)) return false;
        origin = start;
        target = next;
        duration = millis;
        elapsed = 0;
        previous = System.nanoTime();
        return true;
    }

    static ChunkPos chunk(Vec3 point) { return new ChunkPos(BlockPos.containing(point)); }

    Vec3 next(Vec3 current) {
        if (target == null) return null;
        long now = System.nanoTime();
        // 一个游戏刻内的位移由相机使用 partialTick 连续插值。避免 49 ms 的刻再等整整一刻。
        elapsed = duration <= 50 ? duration : Math.min(duration, elapsed + (now - previous) / 1_000_000.0);
        previous = now;
        double t = elapsed / duration;
        var desired = elapsed == duration ? target : origin.lerp(target, t * t * (3 - 2 * t));
        // 即使一帧能到达很远的目标，也逐个经过相邻区块。
        double span = Math.max(Math.abs(desired.x - current.x), Math.abs(desired.z - current.z));
        return span > 16 ? current.lerp(desired, 16 / span) : desired;
    }

    void arrived(Vec3 position) {
        previous = System.nanoTime();
        if (position.equals(target)) target = null;
    }
}
