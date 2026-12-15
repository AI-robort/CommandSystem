package org.blackhuhu.commandsystem.test.drone;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.entity.animal.Pig;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;
import org.blackhuhu.commandsystem.api.dashboard.drone.DroneView;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.dashboard.drone.DroneCamera;
import org.blackhuhu.commandsystem.dashboard.drone.DroneScreen;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;

import java.io.IOException;
import java.util.UUID;

import static org.blackhuhu.commandsystem.subsystem.database.FileSystemModule.filesOf;
import static org.blackhuhu.commandsystem.test.drone.DroneClientProbe.*;

/** 两个客户端使用独立目录和连接。所有场景推进依据都来自实际游戏画面和网络同步。 */
final class DronePairClient {
    final DroneRoute route;
    private DroneView view;
    private DroneCamera camera;
    private Vec3 body;
    private final UUID[] seen = new UUID[2];
    private final double[] drawnX = new double[2];
    private int activeFrames, samples, returnFrames;
    private String error;
    boolean finished;

    DronePairClient(DroneRoute route) { this.route = route; }

    String status() {
        return " role=" + route + " state=" + (view == null ? null : view.phase())
                + " drawnX=" + drawnX[0] + "," + drawnX[1];
    }

    void draw(LivingEntity animal) {
        if (!animal.hasCustomName()) return;
        String label = animal.getName().getString();
        if (!label.startsWith("DroneProbe-")) return;
        for (int site = 0; site <= 1; site++) {
            if (!label.equals(route.name(site))) continue;
            if (route == DroneRoute.EAST ? !(animal instanceof Cow) : !(animal instanceof Pig))
                error = "测试实体种类不符 " + label;
            if (seen[site] != null && !animal.getUUID().equals(seen[site])) error = "实体身份被替换";
            seen[site] = animal.getUUID();
            drawnX[site] = animal.getX();
            return;
        }
        error = "绘制了对方的测试实体 " + label;
    }

    private static boolean loaded(Minecraft game, int x, int z) {
        return game.level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false) != null;
    }

    private void isolated(Minecraft game) {
        check(error == null, error);
        // 扫描另一条路线和两侧的视距边缘，包括两端之间的所有过渡区块。
        for (int x = 34; x <= 58; x++) for (int z = -6; z <= 6; z++)
            check(!loaded(game, -route.sign * x, z), "客户端缓存混入对方区块");
        for (var entity : game.level.entitiesForRendering())
            check(!route.foreign(entity.chunkPosition().x), "客户端持有对方远处的实体 " + entity.getUUID());
        samples++;
    }

    private boolean visible(Minecraft game, int site, int offset, Block block) {
        if (seen[site] == null || Math.abs(drawnX[site] - route.x(site, offset)) > 0.01) return false;
        var center = route.center(site);
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++)
            if (!loaded(game, center.x + x, center.z + z)) return false;
        return game.level.getBlockState(route.marker(site)).is(block);
    }

    private void move(int blocks, int millis) {
        check(view.moveBy(new Vec3(route.sign * blocks, 0, 0), millis), "无人机拒绝平移");
    }

    boolean advance(Minecraft game, int step, int frames, Vec3 eye, boolean ortho, int sections) throws IOException {
        check(game.level != null && game.player != null, "客户端意外断开");
        isolated(game);
        var pack = filesOf(DatabaseNetwork.client()).get(ControlPack.KEY, ControlPack.class).orElseThrow().currentKey();
        if (step == 2 && pack.isEmpty()) return false;
        check(pack.orElseThrow().equals(route.pack), "控制包被其他玩家改变");
        if (body != null) check(body.distanceTo(game.player.position()) < 0.05, "玩家本体发生位移");
        if (step >= 4 && step <= 8 || step >= 9 && step <= 10 && route == DroneRoute.WEST) {
            check(view.phase() == DroneView.Phase.ACTIVE && DroneCamera.active() == camera
                    && view.mainPage().orElseThrow().packKey().equals(route.pack), "原观察或页面丢失");
            if (ortho && sections > 0) activeFrames++;
        }
        switch (step) {
            case 2 -> {
                if (game.getConnection().getOnlinePlayerIds().size() != 2) return false;
                check(!loaded(game, route.center(0).x, 0) && !loaded(game, route.center(1).x, 0), "远端提前加载");
                body = game.player.position();
                log("PAIR " + route + " players=2 pack=" + route.pack + " body=" + body);
                pressV(game);
            }
            case 3 -> {
                if (!(game.screen instanceof DroneScreen) || !ortho || sections < 1) return false;
                view = DatabaseNetwork.clientBackend().get(DroneView.KEY, DroneView.class).orElseThrow();
                camera = DroneCamera.active();
                check(camera != null && view.teleport(route.camera(0, 0)), "未进入无人机或拒绝目标");
            }
            case 4, 7 -> {
                int site = step == 4 ? 0 : 1;
                if (!ortho || sections == 0 || eye.distanceTo(route.camera(site, 0)) > 0.01
                        || !visible(game, site, 0, route.initial)) return false;
                if (site == 1) check(!loaded(game, route.center(0).x, 0), "移动后旧区域没有释放");
                log("SEEN " + route + " site=" + site + " eye=" + eye + " sections=" + sections
                        + " block=" + route.initial + " uuid=" + seen[site]);
                // 两格平移也让服务端确认本客户端已经实际看到自己的方块和实体。
                move(2, 400);
            }
            case 5, 8 -> {
                int site = step == 5 ? 0 : 1;
                if (!visible(game, site, 2, route.changed) || eye.distanceTo(route.camera(site, 2)) > 0.01)
                    return false;
                log("UPDATE " + route + " site=" + site + " block=" + route.changed + " renderedX=" + drawnX[site]);
                if (site == 0) move(190, 3000);
                else if (route == DroneRoute.EAST) pressV(game);
            }
            case 6 -> {
                if (Math.abs(eye.x - route.x(0, 2)) < 0.1) return false;
                check(Math.abs(eye.x - route.x(1, 0)) > 0.1, "跨区移动缺少中间帧");
                log("TRAVEL intermediateEye=" + eye);
            }
            case 9 -> {
                if (route == DroneRoute.EAST) {
                    if (!returned(game, ortho, sections)) return false;
                    if (++returnFrames < 55) return false;
                    log("STANDBY player=" + game.player.position() + " remoteReleased=true");
                    finished = true;
                } else {
                    if (!visible(game, 1, 4, Blocks.IRON_BLOCK) || !ortho || sections < 1) return false;
                    log("PEER_STANDBY cameraActive=true block=iron renderedX=" + drawnX[1]);
                    move(2, 400);
                }
            }
            case 10 -> {
                if (game.getConnection().getOnlinePlayerIds().size() != 1
                        || !visible(game, 1, 6, Blocks.COPPER_BLOCK) || !ortho || sections < 1) return false;
                log("PEER_DISCONNECTED cameraActive=true block=copper renderedX=" + drawnX[1]);
                pressV(game);
            }
            case 11 -> {
                if (!returned(game, ortho, sections) || frames < 16 || ++returnFrames < 15) return false;
                finished = true;
            }
            default -> throw new AssertionError("无效阶段 " + step);
        }
        if (finished) log("ISOLATION " + route + " samples=" + samples + " activeTicks=" + activeFrames
                + " foreignChunks=0 foreignEntities=0 bodyUnmoved=true");
        return true;
    }

    private boolean returned(Minecraft game, boolean ortho, int sections) {
        return view.phase() == DroneView.Phase.STANDBY && !ortho && sections > 0 && game.screen == null
                && game.getCameraEntity() == game.player && !loaded(game, route.center(1).x, 0);
    }
}
