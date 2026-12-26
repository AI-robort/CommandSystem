package org.blackhuhu.commandsystem.subsystem.drone;

import net.minecraft.world.phys.Vec3;
import org.blackhuhu.commandsystem.api.subsystem.drone.DroneView.Pose;

/** 只推进本端朝向。增量保留指定方向和圈数，绝对目标取最近的等价偏航。 */
final class DroneRotation {
    private double yaw = Pose.INITIAL_YAW;
    private double pitch = Pose.INITIAL_PITCH;
    private double fromYaw, fromPitch, arc, remaining;
    private double targetYaw = yaw, targetPitch = pitch;
    private long started, duration;

    void restore(Pose pose) {
        yaw = targetYaw = pose.yaw();
        pitch = targetPitch = pose.pitch();
        remaining = 0;
        duration = 0;
    }

    Pose pose(Vec3 reached) { return new Pose(reached, yaw, pitch); }

    private static double wrap(double degrees) {
        double value = degrees % 360.0;
        if (value < 0) value += 360.0;
        return value == 0 || value == 360 ? 0 : value;
    }

    boolean turn(boolean relative, double horizontal, double vertical, long millis, long now) {
        double nextPitch = relative ? targetPitch + vertical : vertical;
        if (!Double.isFinite(horizontal) || !Double.isFinite(nextPitch) || millis < 0
                || nextPitch < Pose.MIN_PITCH || nextPitch > Pose.MAX_PITCH) return false;
        double nextYaw = relative ? wrap(targetYaw + horizontal % 360.0) : wrap(horizontal);
        double delta = relative ? remaining + horizontal : Math.IEEEremainder(nextYaw - yaw, 360.0);
        if (!Double.isFinite(delta)) return false;

        fromYaw = yaw;
        fromPitch = pitch;
        targetYaw = nextYaw;
        targetPitch = nextPitch;
        arc = remaining = delta;
        started = now;
        duration = millis;
        if (millis == 0) finish();
        return true;
    }

    boolean advance(long now) {
        if (duration == 0) return false;
        double t = (now - started) / 1_000_000.0 / duration;
        if (t >= 1) finish();
        else {
            double fraction = t * t * (3 - 2 * t);
            yaw = wrap(fromYaw + (arc * fraction) % 360.0);
            pitch = fromPitch + (targetPitch - fromPitch) * fraction;
            remaining = arc * (1 - fraction);
        }
        return true;
    }

    private void finish() {
        yaw = targetYaw;
        pitch = targetPitch;
        remaining = 0;
        duration = 0;
    }
}
