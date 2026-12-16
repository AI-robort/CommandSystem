package org.blackhuhu.commandsystem.test.drone;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.core.BlockPos;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.animal.Cow;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.RenderLivingEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.dashboard.drone.DroneView;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ControlPackCatalog;
import org.blackhuhu.commandsystem.dashboard.drone.DroneCamera;
import org.blackhuhu.commandsystem.dashboard.drone.DroneScreen;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import static org.blackhuhu.commandsystem.subsystem.database.FileSystemModule.filesOf;

/** 独立客户端只通过 NeoForge 和原版 TCP 连接取得包、区块与实体，不访问服务端的对象或存档。 */
@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class DroneClientProbe {
    private static final Path DIR = Path.of(System.getProperty("commandsystem.droneNetworkCheck"));
    private static final DronePairClient PAIR = System.getProperty("commandsystem.droneRole") == null ? null
            : new DronePairClient(DroneRoute.valueOf(System.getProperty("commandsystem.droneRole")));
    private static final Vec3 REMOTE = new Vec3(648.5, -36, 12.5);
    private static final BlockPos GOLD = new BlockPos(648, -60, 1);
    private static final List<String> BUTTONS = List.of("向西", "向北", "向南", "向东", "拉近", "拉远", "归位");
    private static final String FIRST = "resource:commandsystem:frontier", SECOND = "resource:commandsystem:skyline";

    private static int step, waited, frames, sections, firstHeight;
    private static RemoteGameProbe commands;
    private static boolean ortho, done;
    private static Vec3 eye, body, home;
    private static DroneCamera entity;
    private static DroneView view;
    private static UUID cow;
    private static double cowX;
    private static CompletableFuture<Void> pending;

    static void log(String line) throws IOException {
        Files.writeString(DIR.resolve(PAIR != null && PAIR.route == DroneRoute.WEST ? "peer.txt" : "client.txt"), line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    @SubscribeEvent public static void draw(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) return;
        var matrix = event.getProjectionMatrix();
        ortho = Math.abs(matrix.m33() - 1) < 1e-5 && Math.abs(matrix.m23()) < 1e-5;
        eye = event.getCamera().getPosition();
        sections = Minecraft.getInstance().levelRenderer.countRenderedSections();
        frames++;
    }

    @SubscribeEvent public static void drawEntity(RenderLivingEvent.Post<?, ?> event) {
        if (PAIR != null) {
            PAIR.draw(event.getEntity());
            return;
        }
        if (event.getEntity() instanceof Cow animal && animal.hasCustomName()
                && animal.getName().getString().equals("TCP probe")) {
            cow = animal.getUUID();
            cowX = animal.getX();
        }
    }

    /** 用实际 Screen 的绘制过程核对渲染几何和输入坐标。 */
    private static final class Bar extends GuiGraphics {
        final Map<String, Vector3f> labels = new HashMap<>();
        int bottom;

        Bar(Minecraft game) {
            super(game, game.renderBuffers().bufferSource());
            game.screen.render(this, 0, 0, 0);
        }

        @Override public void fill(int left, int top, int right, int end, int color) {
            if (right - left >= 200 && end - top == 21 && containsPointInScissor(left, end - 1))
                bottom = Math.max(bottom, end);
        }

        @Override public int drawString(Font font, FormattedCharSequence text, int x, int y, int color, boolean shadow) {
            var label = new StringBuilder();
            text.accept((i, style, point) -> { label.appendCodePoint(point); return true; });
            int w = font.width(text);
            var center = new Vector3f(x + w * 0.5f, y + font.lineHeight * 0.5f, 0).mulPosition(pose().last().pose());
            if (containsPointInScissor((int)center.x, (int)center.y)) labels.put(label.toString(), center);
            return x + w;
        }

        boolean verified(String title) throws IOException {
            if (bottom != guiHeight() || !labels.containsKey(title) || !labels.keySet().containsAll(BUTTONS)) return false;
            float previous = -1;
            for (var text : BUTTONS) {
                var point = labels.get(text);
                check(point.x > previous && point.x < guiWidth() && point.y >= bottom - 21 && point.y < bottom,
                        "按键坐标不在底栏 " + text + " " + point);
                previous = point.x;
            }
            log("BAR pack=" + title + " gui=" + guiWidth() + "x" + guiHeight() + " lowerEdge=" + bottom
                    + " gap=" + (guiHeight() - bottom) + " buttons=" + BUTTONS.size());
            return true;
        }
    }

    static void pressV(Minecraft game) {
        if (game.screen instanceof DroneScreen screen) {
            check(screen.keyPressed(GLFW.GLFW_KEY_V, 0, 0), "Screen 未接收 V");
        } else {
            check(game.screen == null, "前台被占用 " + game.screen);
            KeyMapping.click(InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_V));
        }
    }

    private static void select(String key) {
        pending = DatabaseNetwork.clientBackend().execute("control_pack select " + key)
                .thenAccept(reply -> check("SUCCESS".equals(reply.getString("code")), "选包失败 " + reply))
                .toCompletableFuture();
    }

    private static boolean remoteLoaded(Minecraft game) {
        return game.level.getChunkSource().getChunk(40, 0, ChunkStatus.FULL, false) != null;
    }

    @SubscribeEvent public static void tick(ClientTickEvent.Post event) throws IOException {
        if (done) return;
        var game = Minecraft.getInstance();
        try {
            if (PAIR != null && Files.exists(DIR.resolve("stop"))) {
                done = true;
                game.stop();
                return;
            }
            if (++waited > (PAIR == null ? 750 : 1600)) throw new AssertionError("超时 " + status(game));
            if (waited == 100) log("WAIT " + status(game));
            if (pending != null) {
                if (!pending.isDone()) return;
                pending.join();
                pending = null;
            }
            if (!advance(game)) return;
            step++;
            frames = waited = 0;
        } catch (Throwable error) {
            log("FAIL " + status(game) + " " + error);
            error.printStackTrace();
            done = true;
            game.stop();
        }
    }

    private static String status(Minecraft game) {
        return "step=" + step + " screen=" + game.screen + " phase=" + (view == null ? null : view.phase())
                + " eye=" + eye + " sections=" + sections + (PAIR == null ? " cow=" + cow + " x=" + cowX : PAIR.status());
    }

    private static boolean advance(Minecraft game) throws IOException {
        var db = DatabaseNetwork.client();
        if (step == 2) {
            if (db.accountTag() == null) return false;
            if (commands == null) commands = new RemoteGameProbe(null, db.accountTag().account());
            if (!commands.poll()) return false;
        }
        if (PAIR != null && step >= 2) {
            if (PAIR.advance(game, step, frames, eye, ortho, sections)) {
                if (PAIR.finished) finish(game);
                return true;
            }
            return false;
        }
        switch (step) {
            case 0 -> {
                if (!(game.screen instanceof TitleScreen) || game.getOverlay() != null) return false;
                String address = "127.0.0.1:" + Integer.parseInt(Files.readString(DIR.resolve("ready.txt")).trim());
                log("CONNECT pid=" + ProcessHandle.current().pid() + " address=" + address);
                var info = new ServerData("Drone network check", address, ServerData.Type.OTHER);
                ConnectScreen.startConnecting(game.screen, game, ServerAddress.parseString(address), info, true, null);
            }
            case 1 -> {
                if (game.player == null || game.level == null || game.screen != null || game.getOverlay() != null) return false;
                check(game.getSingleplayerServer() == null && !game.getConnection().getConnection().isMemoryConnection(),
                        "客户端没有连接独立服");
                var catalog = db.get(ControlPackCatalog.KEY, ControlPackCatalog.class).orElseThrow().snapshot(null);
                if (!catalog.ready()) return false;
                check(catalog.entries().stream().noneMatch(e -> e.key().equals("custom:ai_only")), "服务端泄露 AI 专用包");
                check(catalog.entries().stream().filter(e -> e.selectable()).count() == 2, "双端包资格异常");
                log("ELIGIBILITY visibleFull=2 hiddenAi=true");
                check(!remoteLoaded(game), "初始状态已经有目标区块");
                log("JOIN tcp=true integrated=false player=" + game.player.getUUID() + " initialRemote=false");
                if (PAIR != null) {
                    check(game.player.getGameProfile().getName().equals(PAIR.route.player), "客户端身份错误");
                    select(PAIR.route.pack);
                } else select(FIRST);
            }
            case 2 -> {
                if (filesOf(db).get(ControlPack.KEY, ControlPack.class).orElseThrow().currentKey().filter(FIRST::equals).isEmpty())
                    return false;
                body = game.player.position();
                pressV(game);
            }
            case 3 -> {
                if (!(game.screen instanceof DroneScreen) || !ortho || sections < 1) return false;
                view = DatabaseNetwork.clientBackend().get(DroneView.KEY, DroneView.class).orElseThrow();
                var bar = new Bar(game);
                if (!bar.verified("边境前哨")) return false;
                check(view.phase() == DroneView.Phase.ACTIVE && DroneCamera.active() != null, "V 没有进入无人机");
                entity = DroneCamera.active();
                home = eye;
                firstHeight = game.screen.height;
                var east = bar.labels.get("向东");
                check(game.screen.mouseClicked(east.x, east.y, 0), "移到底部后按钮没有命中");
                game.screen.mouseReleased(east.x, east.y, 0);
            }
            case 4 -> {
                if (Math.abs(eye.x - home.x - 8) > 0.001) return false;
                log("OPEN v=true ortho=true bottomClick=true east=8");
                game.options.guiScale().set(1);
                game.resizeDisplay();
            }
            case 5 -> {
                if (game.screen.height == firstHeight || !new Bar(game).verified("边境前哨")) return false;
                check(!remoteLoaded(game) && view.teleport(REMOTE), "不能申请远处观察");
            }
            case 6 -> {
                if (eye.distanceTo(REMOTE) > 0.01 || !remoteLoaded(game) || !ortho || sections < 1 || cow == null) return false;
                check(game.level.getBlockState(GOLD).is(Blocks.GOLD_BLOCK), "没有收到服务端金块");
                check(game.player.position().distanceTo(body) < 0.05, "远处观察时玩家本体移动");
                log("REMOTE eye=" + eye + " sections=" + sections + " goldBlock=true renderedCow=" + cow + " x=" + cowX);
            }
            case 7 -> {
                if (cowX < 650.4) return false;
                log("ENTITY_UPDATE renderedX=" + cowX);
                pressV(game);
            }
            case 8 -> {
                if (frames < 4 || ortho || remoteLoaded(game) || sections < 1
                        || game.getCameraEntity() != game.player || game.screen != null) return false;
                check(view.phase() == DroneView.Phase.STANDBY && game.player.position().distanceTo(body) < 0.05,
                        "没有回到玩家本体");
                log("RETURN v=true player=" + body + " remoteLoaded=false");
                cow = null;
                pressV(game);
            }
            case 9 -> {
                if (view.phase() != DroneView.Phase.ACTIVE || eye.distanceTo(REMOTE) > 0.01 || !ortho
                        || !remoteLoaded(game) || sections < 1 || cow == null) return false;
                check(DroneCamera.active() == entity && game.level.getBlockState(GOLD).is(Blocks.GOLD_BLOCK),
                        "重新按 V 未恢复原观察");
                log("RESUME sameCamera=true eye=" + eye + " sections=" + sections + " renderedCow=" + cow);
                pressV(game);
            }
            case 10 -> {
                if (game.screen != null || remoteLoaded(game) || ortho || sections < 1) return false;
                select(SECOND);
            }
            case 11 -> {
                if (view.phase() != DroneView.Phase.OFF ||
                        filesOf(db).get(ControlPack.KEY, ControlPack.class).orElseThrow().currentKey().filter(SECOND::equals).isEmpty())
                    return false;
                pressV(game);
            }
            case 12 -> {
                if (!(game.screen instanceof DroneScreen) || !new Bar(game).verified("云端航线")) return false;
                game.options.guiScale().set(2);
                game.resizeDisplay();
            }
            case 13 -> {
                if (game.screen.height != firstHeight || !new Bar(game).verified("云端航线")) return false;
                pressV(game);
            }
            case 14 -> {
                if (frames < 4 || game.screen != null || ortho || game.getCameraEntity() != game.player) return false;
                finish(game);
            }
            default -> throw new AssertionError("未知阶段 " + step);
        }
        return true;
    }

    private static void finish(Minecraft game) throws IOException {
        done = true;
        game.level.disconnect();
        game.disconnect();
        log("PASS");
        game.stop();
    }
}
