package org.blackhuhu.commandsystem.dashboard.drone;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Marker;
import org.blackhuhu.commandsystem.api.dashboard.drone.DroneView.Pose;
import org.joml.Matrix4f;

import java.util.function.DoubleSupplier;

/** 后端创建的本地相机实体。渲染钩子只检查当前相机，不会因此实例化后端模块。 */
public final class DroneCamera extends Marker {
    private final DoubleSupplier viewHeight;

    public DroneCamera(ClientLevel level, DoubleSupplier viewHeight) {
        super(EntityType.MARKER, level);
        this.viewHeight = viewHeight;
    }

    public void place(Pose pose) {
        setPos(pose.position());
        setYRot(pose.yaw());
        setXRot(pose.pitch());
        setOldPosAndRot();
    }

    public static DroneCamera active() {
        return Minecraft.getInstance().getCameraEntity() instanceof DroneCamera camera ? camera : null;
    }

    public static Entity renderOrigin(Entity player) {
        var camera = active();
        return camera == null ? player : camera;
    }

    public Matrix4f projection() {
        var game = Minecraft.getInstance();
        var window = game.getWindow();
        float y = (float) (viewHeight.getAsDouble() / 2);
        float x = y * window.getWidth() / Math.max(1, window.getHeight());
        return new Matrix4f().setOrtho(-x, x, -y, y, 0.05f, game.gameRenderer.getDepthFar());
    }
}
