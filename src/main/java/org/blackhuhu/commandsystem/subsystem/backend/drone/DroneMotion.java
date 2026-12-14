package org.blackhuhu.commandsystem.subsystem.backend.drone;

import net.minecraft.world.phys.Vec3;

import java.util.function.Predicate;

/** 只保留一个目标。等待区块时冻结下一步和已耗时，网络延迟不会变成一次大跳。 */
final class DroneMotion {
    private Vec3 start, target, pending;
    private long previous;
    private double duration, elapsed, nextTime;

    void begin(Vec3 from, Vec3 to, long millis, long now) {
        start = from;
        target = to;
        duration = millis;
        previous = now;
        elapsed = 0;
        pending = null;
    }

    Vec3 focus(Vec3 current) { return pending == null ? current : pending; }
    void cancel() { target = pending = null; }

    Vec3 advance(long now, boolean active, Predicate<Vec3> loaded) {
        if (target == null) return null;
        double step = Math.max(0, now - previous) / 1_000_000.0;
        previous = now;
        if (!active) return null;
        if (pending == null) {
            nextTime = Math.min(duration, elapsed + step);
            double t = duration == 0 ? 1 : nextTime / duration;
            pending = t >= 1 ? target : start.lerp(target, t * t * (3 - 2 * t));
        }
        if (!loaded.test(pending)) return null;
        var next = pending;
        pending = null;
        elapsed = nextTime;
        if (elapsed >= duration) cancel();
        return next;
    }
}
