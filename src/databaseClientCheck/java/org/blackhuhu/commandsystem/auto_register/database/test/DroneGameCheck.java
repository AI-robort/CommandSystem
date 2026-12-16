package org.blackhuhu.commandsystem.auto_register.database.test;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.RenderLivingEvent;
import org.blackhuhu.commandsystem.api.dashboard.drone.DroneView;
import org.blackhuhu.commandsystem.api.database.terrain.TerrainView;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ControlPackCatalog;
import org.blackhuhu.commandsystem.dashboard.drone.DroneCamera;
import org.blackhuhu.commandsystem.api.database.drone.DroneState;
import org.blackhuhu.commandsystem.dashboard.drone.DroneScreen;
import org.blackhuhu.commandsystem.dashboard.drone.DroneTracking;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import static org.blackhuhu.commandsystem.subsystem.database.FileSystemModule.filesOf;

/** 真实客户端和集成服务端。区块由无人机加载，探针不得用 getChunk 主动获取远处区块。 */
final class DroneGameCheck {
    private static final String PACK = "resource:commandsystem:frontier";
    private static final String OTHER = "resource:commandsystem:skyline";
    private static final String CUSTOM = "custom:drone_test";
    private static final Path CUSTOM_ROOT = DatabasePaths.root().resolve("custom/drone_test");
    private static final Path MAIN = CUSTOM_ROOT.resolve("drone_selector/pages/main.html");
    private static final Vec3 REMOTE = new Vec3(384.5, -36, 12.5);
    private static final ChunkPos CENTER = new ChunkPos(BlockPos.containing(REMOTE));
    private final Consumer<String> log;
    private final MinecraftServer server;
    private final UUID player;
    private final DroneView view = DatabaseNetwork.clientBackend().get(DroneView.KEY, DroneView.class).orElseThrow();
    private int stage, waited, frames, sections;
    private float scale, baseScale, yaw, pitch, savedScale;
    private DroneCamera entity;
    private DroneState.Snapshot parked;
    private final DroneState state = DatabaseNetwork.client().get(DroneState.KEY, DroneState.class).orElseThrow();
    private Vec3 walked;
    private boolean ortho, intermediate, rendered;
    private Vec3 eye, body, home;
    private DroneView.MainPage ref;
    private DroneScreen screen;
    private volatile int cow = -1;
    private CompletableFuture<?> pending;
    private TerrainView.Observation observation;
    private CompletableFuture<Boolean> unloaded;

    static void beforeWorld() throws IOException {
        Files.createDirectory(CUSTOM_ROOT);
        Files.writeString(CUSTOM_ROOT.resolve("build.json"), "{\"manifest\":{},\"client_build\":{\"gui\":{\"drone\":\"drone_selector/gui.json\"}},\"server_build\":{\"lua\":{\"main\":\"rules.lua\"}}}");
        Files.writeString(Files.createDirectory(CUSTOM_ROOT.resolve("drone_selector")).resolve("gui.json"),
                "{\"import\":{\"main\":\"pages/main.html\"},\"layers\":[{\"key\":\"html\",\"data\":{\"page\":\"main\"}}]}");
        Files.writeString(CUSTOM_ROOT.resolve("rules.lua"), "return {}");
        writePage("before-selection");
    }

    private static void writePage(String text) throws IOException {
        Files.createDirectories(MAIN.getParent());
        Files.writeString(MAIN, "<template><text text='" + text + "' style='height: 18px'/></template>");
    }

    DroneGameCheck(Minecraft game, Consumer<String> log) {
        this.log = log;
        player = game.player.getUUID();
        server = game.getSingleplayerServer();
    }

    void frame(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) return;
        var matrix = event.getProjectionMatrix();
        ortho = Math.abs(matrix.m33() - 1) < 1e-5 && Math.abs(matrix.m23()) < 1e-5;
        scale = matrix.m11();
        eye = event.getCamera().getPosition();
        yaw = event.getCamera().getYRot();
        pitch = event.getCamera().getXRot();
        sections = Minecraft.getInstance().levelRenderer.countRenderedSections();
        frames++;
    }

    void living(RenderLivingEvent.Post<?, ?> event) {
        if (cow != -1 && cow == event.getEntity().getId()) rendered = true;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void pressV() {
        KeyMapping.click(InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_V));
    }

    private void select(String key) {
        pending = DatabaseNetwork.clientBackend().execute("control_pack select " + key)
                .thenAccept(result -> check("SUCCESS".equals(result.getString("code")), "select " + result)).toCompletableFuture();
    }

    private static void click(Minecraft game, DashboardGameCheck.TextProbe probe, String text) {
        int i = probe.lines.indexOf(text);
        check(i >= 0, "找不到无人机按钮 " + text + " " + probe.lines);
        float x = probe.centers.get(i), y = probe.middleY.get(i);
        check(game.screen.mouseClicked(x, y, 0), "按钮未命中 " + text);
        game.screen.mouseReleased(x, y, 0);
    }

    boolean tick(Minecraft game) throws IOException {
        if (pending != null) {
            if (!pending.isDone()) return false;
            pending.join();
            pending = null;
        }
        var client = DatabaseNetwork.client();
        var probe = new DashboardGameCheck.TextProbe(game);
        if (game.screen instanceof DroneScreen) game.screen.render(probe, 0, 0, 0);
        if (++waited == 80 || waited > 550) {
            String state = "stage=" + stage + " phase=" + view.phase() + " screen=" + game.screen
                    + " pose=" + view.pose() + " eye=" + eye + " scale=" + scale + " ortho=" + ortho
                    + " sections=" + sections + " lines=" + probe.lines + " entity=" + game.level.getEntity(cow)
                    + " rendered=" + rendered;
            log.accept("DRONE_WAIT " + state);
            check(waited < 550, state);
        }
        switch (stage) {
            case 0 -> {
                if (!client.get(ControlPackCatalog.KEY, ControlPackCatalog.class).orElseThrow().snapshot(null).ready()) return false;
                check(game.getCameraEntity() == game.player && state.current().isEmpty()
                        && view.phase() == DroneView.Phase.OFF, "初始化时切换了相机");
                check(!client.has(TerrainView.KEY, TerrainView.class), "客户端注册了地形库");
                check(Files.notExists(DatabasePaths.root().resolve("terrain")), "地形生成目录");
                pressV();
            }
            case 1 -> {
                if (waited < 3) return false;
                check(view.phase() == DroneView.Phase.OFF && game.screen == null, "未选包时进入");
                select(PACK);
            }
            case 2 -> {
                if (!filesOf(client).get(ControlPack.KEY, ControlPack.class).orElseThrow().currentKey().filter(PACK::equals).isPresent()) return false;
                check(game.level.getChunkSource().getChunk(CENTER.x, CENTER.z, ChunkStatus.FULL, false) == null, "远端已提前到达");
                body = game.player.position();
                pressV();
                log.accept("DRONE_SELECT beforeSelectionRejected=true serverOnly=true terrainDirectory=false");
            }
            case 3 -> {
                if (!probe.lines.contains("向东") || !ortho || sections == 0) return false;
                check(probe.lines.contains("边境前哨") && probe.clipped.isEmpty(), "页面不符 " + probe.lines + probe.clipped);
                ref = view.mainPage().orElseThrow();
                check(ref.source().entryPath().equals("controlPack:drone_selector/gui.json") && ref.packKey().equals(PACK), "主页面来源");
                screen = (DroneScreen) game.screen;
                home = view.pose().orElseThrow().position();
                baseScale = scale;
                check(eye.distanceTo(home) < 0.01 && DroneCamera.active() != null, "相机未接管");
                pending = DatabaseNetwork.clientBackend().execute("drone move 500 0 0 10").thenAccept(reply ->
                        check("FORBIDDEN".equals(reply.getString("code")), "无界面来源的指令不应控制无人机"))
                        .toCompletableFuture();
                log.accept("DRONE_OPEN bound=" + ref.packKey() + " eye=" + eye + " sections=" + sections + " buttons=" + probe.lines);
                check(screen.mouseScrolled(5, screen.height - 5, 0, 2), "滚轮未缩放");
            }
            case 4 -> {
                if (frames < 2 || scale <= baseScale) return false;
                check(ortho && eye.distanceTo(home) < 0.01 && sections > 0, "正交拉近失败");
                log.accept("DRONE_ZOOM_IN old=" + baseScale + " new=" + scale + " sections=" + sections);
                check(screen.mouseScrolled(5, screen.height - 5, 0, -3), "滚轮未拉远");
            }
            case 5 -> {
                if (frames < 2 || scale >= baseScale) return false;
                check(ortho && sections > 0, "正交拉远失败");
                log.accept("DRONE_ZOOM_OUT scale=" + scale + " sections=" + sections);
                click(game, probe, "拉近");
            }
            case 6 -> {
                if (Math.abs(scale - baseScale) > 0.00001) return false;
                // 从底栏的“拉近”移到画面中央，再点一次，不能继续缩放。
                int x = screen.width / 2, y = screen.height / 2;
                screen.mouseMoved(x, y);
                boolean pressed = screen.mouseClicked(x, y, 0);
                boolean released = screen.mouseReleased(x, y, 0);
                check(!pressed && !released, "空白处点击误投给了拉近按钮");
                click(game, probe, "向东");
            }
            case 7 -> {
                double distance = view.pose().orElseThrow().position().x - home.x;
                if (distance <= 0) return false;
                check(distance < 8, "平滑移动没有中间帧");
                intermediate = true;
                click(game, probe, "向东");
            }
            case 8 -> {
                if (Math.abs(eye.x - home.x - 16) > 0.001) return false;
                check(intermediate && game.player.position().distanceTo(body) < 0.05, "本体移动");
                check(Math.abs(scale - baseScale) <= 0.00001, "移开后点击触发了额外的缩放");
                log.accept("DRONE_COMMAND smooth=true cumulative=16 zoom=true bodyUnmoved=true blankIgnored=true");
                click(game, probe, "归位");
            }
            case 9 -> {
                if (eye.distanceTo(home) > 0.01) return false;
                game.setScreen(new InventoryScreen(game.player));
                check(view.phase() == DroneView.Phase.COVERED && view.mainPage().orElseThrow() == ref, "被遮挡时丢失引用");
                check(!view.moveBy(new Vec3(1, 0, 0), 100), "被遮挡后仍可输入");
            }
            case 10 -> {
                if (waited < 3) return false;
                game.setScreen(null);
            }
            case 11 -> {
                if (game.screen != screen || frames < 2) return false;
                game.resizeDisplay();
                check(view.mainPage().orElseThrow() == ref && view.enter().toCompletableFuture().join(), "恢复时重建引用");
                check(!view.teleport(new Vec3(31000000, 0, 0)), "世界边界外仍受理");
                check(view.teleport(REMOTE), "拒绝远处坐标");
                log.accept("DRONE_COVER sameRef=true sameScreen=true teleportButton=true border=true");
            }
            case 12 -> {
                if (eye.distanceTo(REMOTE) > 0.01) {
                    check(eye.distanceTo(home) < 0.01, "瞬移经过中间位置");
                    return false;
                }
                if (frames < 3 || sections == 0) return false;
                check(game.level.getChunkSource().getChunk(CENTER.x, CENTER.z, ChunkStatus.FULL, false) != null,
                        "远处区块缺失");
                pending = server.submit(() -> {
                    var user = server.getPlayerList().getPlayer(player);
                    var world = user.serverLevel();
                    var database = DatabaseNetwork.server(server).forPlayer(player);
                    var terrain = database.get(TerrainView.KEY, TerrainView.class).orElseThrow();
                    observation = terrain.observe(user);
                    check(DroneTracking.center(user).equals(CENTER) && observation.request(CENTER), "远处观察未就绪");
                    check(!observation.request(new ChunkPos(9000, 9000)), "观察加载了未发送区块");
                    int y = observation.surfaceY(384, 1).orElseThrow();
                    var pos = new BlockPos(384, y, 1);
                    world.setBlockAndUpdate(pos, Blocks.GOLD_BLOCK.defaultBlockState());
                    check(observation.surfaceY(384, 1).orElseThrow() == y + 1, "高度图未更新");
                    var testCow = EntityType.COW.create(world);
                    testCow.moveTo(384.5, y + 1, 1.5, 0, 0);
                    testCow.setNoAi(true);
                    cow = testCow.getId();
                    check(world.addFreshEntity(testCow), "测试实体生成失败");
                    check(user.position().distanceTo(body) < 0.05, "服务端玩家被移动");
                });
            }
            case 13 -> {
                if (!rendered || game.level.getEntity(cow) == null || sections == 0) return false;
                check(game.level.getBlockState(new BlockPos(384, -60, 1)).is(Blocks.GOLD_BLOCK), "方块变化未同步");
                log.accept("DRONE_REMOTE center=" + CENTER + " sections=" + sections + " blockUpdate=true height=true cowRendered=true");
                check(view.tryPose(new DroneView.Pose(REMOTE, 142.5f, 71)) && view.zoom(2), "设置远处姿态失败");
            }
            case 14 -> {
                if (frames < 3 || scale <= baseScale || yaw != 142.5f || pitch != 71) return false;
                entity = DroneCamera.active();
                parked = state.current().orElseThrow();
                savedScale = scale;
                check(entity != null && parked.pose().position().equals(REMOTE)
                        && Math.abs(2 / scale - parked.viewHeight()) < 0.001, "待机前快照不符");
                log.accept("DRONE_BEFORE eye=" + eye + " yaw=" + yaw + " pitch=" + pitch
                        + " scale=" + savedScale + " viewHeight=" + parked.viewHeight() + " player=" + body);
                check(view.moveBy(new Vec3(8, 0, 0), 500), "无法开始待机前的移动");
                screen.keyPressed(GLFW.GLFW_KEY_V, 0, 0);
                check(state.current().orElseThrow().equals(parked), "待机未取消移动目标");
                check(view.phase() == DroneView.Phase.STANDBY && view.mainPage().isEmpty()
                        && game.getCameraEntity() == game.player && game.screen == null, "V 没有返回本体");
            }
            case 15 -> {
                if (frames < 4 || ortho || game.level.getEntity(cow) != null || sections == 0
                        || game.level.getChunkSource().getChunk(game.player.chunkPosition().x, game.player.chunkPosition().z,
                                ChunkStatus.FULL, false) == null) return false;
                pending = server.submit(() -> {
                    var user = server.getPlayerList().getPlayer(player);
                    check(DroneTracking.center(user).equals(user.chunkPosition())
                            && !user.getChunkTrackingView().contains(CENTER), "退出后服务端仍在追踪");
                    check(observation.surfaceY(384, 1).isEmpty(), "已离开区块仍然可见");
                    observation.close();
                    check(observation.isClosed(), "观察没有关闭");
                    var db = DatabaseNetwork.server(server).forPlayer(player);
                    var second = db.get(TerrainView.KEY, TerrainView.class).orElseThrow().observe(user);
                    check(db.release(TerrainView.KEY) && second.isClosed(), "释放地形模块后仍能观察");
                });
                log.accept("DRONE_EXIT cameraRestored=true perspective=true playerChunks=true remoteGone=true");
                game.player.setYRot(35);
                game.player.setXRot(-12);
                game.options.keyUp.setDown(true);
            }
            case 16 -> {
                check(view.phase() == DroneView.Phase.STANDBY && game.getCameraEntity() == game.player
                        && state.current().orElseThrow().equals(parked), "玩家移动改变了无人机");
                if (game.player.position().distanceTo(body) < 9) return false;
                game.options.keyUp.setDown(false);
            }
            case 17 -> {
                if (waited < 12) return false;
                walked = game.player.position();
                pending = server.submit(() -> {
                    var user = server.getPlayerList().getPlayer(player);
                    check(user.position().distanceTo(body) >= 9, "服务端玩家没有走动");
                    check(user.serverLevel().getChunkSource().getChunkNow(CENTER.x, CENTER.z) == null,
                            "待机时没有释放远处区块");
                });
                log.accept("DRONE_WALK player=" + walked + " distance=" + walked.distanceTo(body)
                        + " serverWalk=true cameraPlayer=true");
                // 不传送玩家。由正常的前进输入和物理移动同步到服务端，等停稳后再次按 V。
            }
            case 18 -> {
                pressV();
            }
            case 19 -> {
                check(game.player.position().distanceTo(walked) < 0.05, "恢复时玩家发生偏移 " + game.player.position());
                if (view.phase() != DroneView.Phase.ACTIVE || !probe.lines.contains("向东")
                        || frames < 4 || !ortho || sections == 0 || waited < 30) return false;
                check(view.mainPage().orElseThrow() != ref, "旧页面复活");
                check(DroneCamera.active() == entity && state.current().orElseThrow().equals(parked),
                        "待机前后实体或快照改变");
                check(eye.distanceTo(parked.pose().position()) < 1e-5 && yaw == parked.pose().yaw()
                        && pitch == parked.pose().pitch() && scale == savedScale, "恢复后实际绘制参数改变");
                pending = server.submit(() -> {
                    var user = server.getPlayerList().getPlayer(player);
                    check(user.position().distanceTo(walked) < 0.05, "恢复时服务端玩家发生偏移");
                    check(DroneTracking.center(user).equals(CENTER), "服务端未重新跟踪无人机位置");
                });
                log.accept("DRONE_RESUME sameEntity=true sameSnapshot=true eye=" + eye + " yaw=" + yaw
                        + " pitch=" + pitch + " scale=" + scale + " sections=" + sections + " player=" + game.player.position());
            }
            case 20 -> {
                select(OTHER);
            }
            case 21 -> {
                if (view.phase() != DroneView.Phase.OFF || game.screen != null) return false;
                check(state.current().isEmpty(), "换包没有清空待机数据");
                check(filesOf(client).get(ControlPack.KEY, ControlPack.class).orElseThrow().currentKey().orElseThrow().equals(OTHER), "换包失败");
                pressV();
            }
            case 22 -> {
                if (!probe.lines.contains("云端航线")) return false;
                check(view.mainPage().orElseThrow().packKey().equals(OTHER), "新页面仍读取旧包");
                game.screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0);
            }
            case 23 -> {
                if (frames < 3) return false;
                check(game.screen == null && view.phase() == DroneView.Phase.OFF && !ortho, "退出后屏幕恢复错误");
                log.accept("DRONE_RELEASE observation=true freshSession=true switchedPack=true escape=true");
                select(CUSTOM);
            }
            case 24 -> {
                if (filesOf(client).get(ControlPack.KEY, ControlPack.class).orElseThrow().currentKey().filter(CUSTOM::equals).isEmpty()) return false;
                // 已选包在两次扫描之间被删除主页面时，也不能接管玩家的相机。
                Files.delete(MAIN);
                pending = view.enter().thenAccept(ok -> check(!ok, "没有主文件却进入视角")).toCompletableFuture();
            }
            case 25 -> {
                check(game.screen == null && game.getCameraEntity() == game.player, "缺页后未还原");
                writePage("before-edit");
                var opening = view.enter();
                view.exit();
                check(!opening.toCompletableFuture().join(), "等待页面时无法取消");
                pressV();
            }
            case 26 -> {
                if (!probe.lines.contains("before-edit")) return false;
                ref = view.mainPage().orElseThrow();
                screen = (DroneScreen)game.screen;
                writePage("after-edit");
            }
            case 27 -> {
                if (!probe.lines.contains("after-edit")) return false;
                check(view.mainPage().orElseThrow() == ref && screen == game.screen && ref.packKey().equals(CUSTOM),
                        "主文件修改后重建了页面");
                log.accept("DRONE_HOT missingRejected=true cancel=true customMainUpdated=true sameRef=true");
                Path replacement = MAIN.resolveSibling("replacement.html");
                Files.writeString(replacement, "<template><text text='after-replace' style='height: 18px'/></template>");
                Files.move(replacement, MAIN, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            case 28 -> {
                if (!probe.lines.contains("after-replace")) return false;
                check(screen == game.screen && view.mainPage().orElseThrow() == ref, "替换文件重建了页面");
                log.accept("DRONE_REPLACE sameRef=true sameScreen=true newText=true");
                Files.writeString(CUSTOM_ROOT.resolve("alt.html"), "<template><text text='switched-entry' style='height:18px'/></template>");
                Files.writeString(CUSTOM_ROOT.resolve("flat.json"), """
                        {"import":{"page":"alt.html"},"layers":[{"key":"html","data":{"page":"page"}}]}
                        """);
                Files.writeString(CUSTOM_ROOT.resolve("build.json"), """
                        {"manifest":{},"client_build":{"gui":{"drone":"flat.json"}},
                         "server_build":{"lua":{"main":"rules.lua"}}}
                        """);
            }
            case 29 -> {
                if (!probe.lines.contains("switched-entry")) return false;
                check(screen == game.screen && view.mainPage().orElseThrow() == ref
                        && ref.source().entryPath().equals("controlPack:flat.json"), "包内 Build 切换丢失界面");
                log.accept("DRONE_BUILD_REDIRECT sameRef=true sameScreen=true changedRoot=true");
                screen.keyPressed(GLFW.GLFW_KEY_V, 0, 0);
            }
            case 30 -> {
                if (unloaded == null) {
                    pending = unloaded = server.submit(() ->
                            server.overworld().getChunkSource().getChunkNow(CENTER.x, CENTER.z) == null);
                    return false;
                }
                if (!unloaded.join()) {
                    unloaded = null;
                    return false;
                }
                check(view.phase() == DroneView.Phase.STANDBY && game.screen == null && !ortho, "视角没有关闭");
                log.accept("DRONE_UNLOADED remoteChunkReleased=true");
                pressV();
            }
            case 31 -> {
                if (!probe.lines.contains("switched-entry")) return false;
                check(DatabaseNetwork.clientBackend().unregisterCommand(DroneView.TOGGLE), "切换指令没有注册");
                game.screen.keyPressed(GLFW.GLFW_KEY_V, 0, 0);
            }
            case 32 -> {
                if (waited < 3) return false;
                check(view.phase() == DroneView.Phase.ACTIVE && DroneCamera.active() != null, "按键绕过后端指令");
                log.accept("DRONE_TOGGLE disabledCommandBlocksKey=true");
                // 在实际持有页面和相机时关闭游戏，验证 GUI 及数据库的退出顺序。
                game.stop();
                check(view.phase() == DroneView.Phase.OFF && game.getCameraEntity() == game.player,
                        "关服时没有先释放相机");
                log.accept("DRONE_SHUTDOWN activePageReleased=true cameraRestored=true");
                return true;
            }
        }
        stage++;
        waited = frames = 0;
        return false;
    }
}
