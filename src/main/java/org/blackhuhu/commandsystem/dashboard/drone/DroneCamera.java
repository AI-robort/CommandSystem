package org.blackhuhu.commandsystem.dashboard.drone;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ViewArea;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher.RenderSection;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Marker;
import org.blackhuhu.commandsystem.api.subsystem.drone.DroneView.Pose;
import org.blackhuhu.commandsystem.database.chunk.TerrainFrame;
import org.jetbrains.annotations.ApiStatus;

/** 原版透视相机的观察实体。只在客户端存在，眼位与无人机重合，不加入世界实体列表。 */
@ApiStatus.Internal
public final class DroneCamera extends Marker {
    private static volatile DroneCamera current;
    private final ClientLevel world;
    private final Entity original;
    private final DroneScreen screen;
    private volatile TerrainFrame terrain;
    private final DroneSections sections = new DroneSections();

    public DroneCamera(ClientLevel level, Pose pose, TerrainFrame terrain) {
        super(EntityType.MARKER, level);
        var game = Minecraft.getInstance();
        world = level;
        original = game.getCameraEntity();
        this.terrain = terrain;
        screen = new DroneScreen();
        place(pose);
        setOldPosAndRot();
    }

    public boolean open() {
        var game = Minecraft.getInstance();
        if (game.level != world || game.screen != null || game.getOverlay() != null || current != null) return false;
        game.setScreen(screen);
        if (game.screen != screen) return false;
        current = this;
        game.setCameraEntity(this);
        game.levelRenderer.allChanged();
        return true;
    }

    /** 用户或其他模块已切到另一台相机时，不能再把它抢回来。 */
    public boolean update(Pose next, TerrainFrame frame) {
        var game = Minecraft.getInstance();
        if (frame == null || game.level != world || active() != this) return false;
        if (game.screen == null && game.getOverlay() == null) game.setScreen(screen);
        terrain = frame;
        // 相机每刻直接接收新姿态，帧间插值交给 Minecraft。地形同步和网格编译不阻塞这里。
        setOldPosAndRot();
        place(next);
        return true;
    }

    public void drive(Pose pose, boolean canMove) {
        var game = Minecraft.getInstance();
        if (game.screen == screen && game.getOverlay() == null) screen.drive(pose, canMove);
    }

    public void close() {
        if (current != this) return;
        current = null;
        var game = Minecraft.getInstance();
        if (game.getCameraEntity() == this) {
            Entity restore = original != null && !original.isRemoved() && original.level() == game.level
                    ? original : game.player;
            game.setCameraEntity(restore);
        }
        if (game.screen == screen) game.setScreen(null);
        if (game.level == world) game.levelRenderer.allChanged();
        sections.clear();
        terrain = null;
    }

    public static DroneCamera active() {
        var camera = current;
        return camera != null && Minecraft.getInstance().getCameraEntity() == camera ? camera : null;
    }

    /** 后台编译只能读取已经发布的快照，不访问游戏主线程的账号表。 */
    public static TerrainFrame frame() {
        var camera = current;
        return camera == null ? null : camera.terrain;
    }

    private void place(Pose pose) {
        setPos(pose.position());
        setYRot((float) pose.yaw());
        setXRot((float) pose.pitch());
    }

    /** 处理 359° 和 0° 之间的短弧。原版 Entity 的默认线性插值会向反方向转一整圈。 */
    @Override public float getViewYRot(float partialTick) {
        return Mth.rotLerp(partialTick, yRotO, getYRot());
    }

    public void select(Camera camera, Frustum frustum, ViewArea view, ObjectArrayList<RenderSection> visible) {
        sections.select(terrain, camera.getPosition(), frustum, view, visible);
    }

    public void compile(SectionRenderDispatcher dispatcher) { sections.compile(dispatcher); }

    public void dirty(int x, int y, int z, boolean player) { sections.dirty(x, y, z, player); }
}
