package org.blackhuhu.commandsystem.chunk;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.dashboard.drone.DroneCamera;
import org.blackhuhu.commandsystem.dashboard.drone.DroneScreen;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryStack;

import java.util.Map;
import java.util.UUID;

import static org.blackhuhu.commandsystem.chunk.ChunkChecks.*;

/** 读取实际绘制后的透视矩阵、相机、区段数和中心像素。 */
@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class DroneRenderCheck {
    private record Frame(boolean drone, boolean perspective, int sections, Vec3 eye, float yaw, float pitch, int red, int green, int blue) {}
    private static volatile Frame last;
    private static volatile boolean sample;
    private static volatile FlightSamples flight;
    private static TurnSamples turn;

    /** 从主相机逐帧采样。跨越 0° 时取有符号短弧，排除按键起步和松开后的帧。 */
    private static final class TurnSamples {
        final boolean yaw;
        final int direction;
        double prior = Double.NaN, degrees, largest;
        int frames, still, backwards;
        long lastTime, longest;

        TurnSamples(boolean yaw, int direction) {
            this.yaw = yaw;
            this.direction = direction;
        }

        void add(float horizontal, float vertical) {
            double angle = yaw ? horizontal : vertical;
            long now = System.nanoTime();
            if (!Double.isNaN(prior)) {
                double step = direction * Math.IEEEremainder(angle - prior, 360);
                if (Math.abs(step) < 1e-5) still++;
                if (step < -0.01) backwards++;
                largest = Math.max(largest, Math.abs(step));
                longest = Math.max(longest, now - lastTime);
                degrees += step;
                frames++;
            }
            prior = angle;
            lastTime = now;
        }
    }
    /** 在 AFTER_LEVEL 记录长按期间相机的实际位移，排除按下之前和抬起之后的画面。 */
    private static final class FlightSamples {
        private Vec3 prior;
        private int frames, stopped, longest, streak;
        private double distance;

        void add(Vec3 eye) {
            if (prior != null) {
                double step = eye.distanceTo(prior);
                distance += step;
                if (step < 1e-6) {
                    stopped++;
                    longest = Math.max(longest, ++streak);
                } else streak = 0;
                frames++;
            }
            prior = eye;
        }
    }

    @SubscribeEvent
    private static void draw(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) return;
        var game = Minecraft.getInstance();
        var matrix = event.getProjectionMatrix();
        var camera = event.getCamera();
        boolean drone = camera.getEntity() instanceof DroneCamera;
        double aspect = (double) game.getWindow().getWidth() / game.getWindow().getHeight();
        double scale = 1 / Math.tan(Math.toRadians(game.options.fov().get() / 2.0));
        boolean perspective = Math.abs(matrix.m33()) < 1e-5 && Math.abs(matrix.m23() + 1) < 1e-5
                && Math.abs(matrix.m11() - scale) < 1e-3 && Math.abs(matrix.m00() * aspect - scale) < 1e-3;
        int r = -1, g = -1, b = -1;
        if (sample) try (var stack = MemoryStack.stackPush()) {
            var color = stack.malloc(4);
            var target = game.getMainRenderTarget();
            GL11.glReadPixels(target.width / 2, target.height / 2, 1, 1, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, color);
            r = Byte.toUnsignedInt(color.get(0));
            g = Byte.toUnsignedInt(color.get(1));
            b = Byte.toUnsignedInt(color.get(2));
        }
        if (turn != null && drone) turn.add(camera.getYRot(), camera.getXRot());
        if (flight != null && drone) flight.add(camera.getPosition());
        last = new Frame(drone, perspective, game.levelRenderer.countRenderedSections(), camera.getPosition(),
                camera.getYRot(), camera.getXRot(), r, g, b);
    }

    static void trace(boolean enabled) { sample = enabled; }
    static void record(String label) { log(label + ": " + last); }
    static void atHeight(double height) {
        until("camera reached height " + height, () -> last.drone && Math.abs(last.eye.y - height) < 0.01);
    }

    static void seam(MinecraftServer server, UUID player) {
        var game = Minecraft.getInstance();
        var origin = game(server, () -> server.getPlayerList().getPlayer(player).chunkPosition());
        int distance = game(server, () -> server.getPlayerList().getViewDistance());
        for (int offset = 0; offset <= 3; offset++) {
            int x = origin.x + distance + offset;
            int z = origin.z - 1;
            var column = new ChunkPos(x, z);
            record Surface(BlockPos pos, int sky, int block) {}
            var expected = game(server, () -> {
                var level = server.overworld();
                var chunk = level.getChunkSource().getChunkNow(x, z);
                if (chunk == null) return null;
                var pos = column.getMiddleBlockPosition(chunk.getHeight(Heightmap.Types.WORLD_SURFACE, 8, 8) + 1);
                return new Surface(pos, level.getBrightness(LightLayer.SKY, pos), level.getBrightness(LightLayer.BLOCK, pos));
            });
            check(expected != null, "seam column not ready " + column);
            var surface = expected.pos();
            log(game(game, () -> {
                var region = new RenderRegionCache().createRegion(game.level, SectionPos.of(surface), false);
                int sky = region.getBrightness(LightLayer.SKY, surface);
                int block = region.getBrightness(LightLayer.BLOCK, surface);
                check(!region.getBlockState(surface.below()).isAir(), "missing surface " + surface);
                check(sky == expected.sky() && block == expected.block(),
                        "light mismatch at " + column + ": " + expected + " got " + sky + "/" + block);
                return "Boundary " + column + " native=" + (game.level.getChunkSource().getChunkNow(x, z) != null)
                        + " native sky=" + game.level.getBrightness(LightLayer.SKY, surface)
                        + " server sky=" + expected.sky() + " render sky=" + sky + " at " + surface
                        + " ground=" + region.getBlockState(surface.below());
            }));
        }
    }

    static void view(String label, double yaw, double pitch) {
        try {
            until(label, () -> {
                var frame = last;
                return frame != null && frame.drone && frame.perspective && frame.sections > 0 && Math.abs(frame.pitch - pitch) < 0.01
                        && Math.abs(Math.IEEEremainder(frame.yaw - yaw, 360)) < 0.01;
            });
        } catch (AssertionError failed) { throw new AssertionError(label + " " + last, failed); }
    }

    static void toggle(UUID player, String key) {
        var game = Minecraft.getInstance();
        var priorView = game(game, () -> game.options.getCameraType());
        int priorFov = game(game, () -> game.options.fov().get());
        var original = game(game, () -> {
            game.options.setCameraType(CameraType.THIRD_PERSON_FRONT);
            game.options.fov().set(82);
            KeyMapping.click(InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_V));
            return game.getCameraEntity();
        });
        view("registered V opening", 180, 25);
        check(game(game, () -> !game.gameRenderer.getMainCamera().isDetached()
                && game.gameRenderer.getMainCamera().getPosition().distanceTo(game.getCameraEntity().position()) < 0.001),
                "camera offset from drone");
        check(game(game, () -> game.screen instanceof DroneScreen && !game.screen.isPauseScreen()
                && game.getCameraEntity() instanceof DroneCamera
                && game.screen.keyPressed(GLFW.GLFW_KEY_V, 0, 0)), "V did not reach drone screen");
        until("V release", () -> game(game, () -> game.screen == null && game.getCameraEntity() == original)
                && !flag(status(player, key), "active") && last != null && !last.drone && last.sections > 0);
        check(game(game, () -> game.options.getCameraType() == CameraType.THIRD_PERSON_FRONT
                && game.gameRenderer.getMainCamera().isDetached() && game.options.fov().get() == 82), "camera settings overwritten");
        game(game, () -> {
            game.options.setCameraType(priorView);
            game.options.fov().set(priorFov);
            return true;
        });
        log("V: mounted perspective, 82 degree FOV and window aspect, front third person restored");
    }

    static void controls(MinecraftServer server, UUID player, String key) {
        var mc = Minecraft.getInstance();
        view("controls", 180, 25);
        var before = last.eye;
        var body = game(server, () -> server.getPlayerList().getPlayer(player).position());
        var screen = game(mc, () -> mc.screen);
        check(screen instanceof DroneScreen, "missing controls");
        game(mc, () -> {
            int forward = mc.options.keyUp.getKey().getValue();
            screen.keyPressed(forward, 0, 0);
            screen.keyReleased(forward, 0, 0);
            screen.keyPressed(GLFW.GLFW_KEY_RIGHT, 0, 0);
            screen.keyReleased(GLFW.GLFW_KEY_RIGHT, 0, 0);
            return true;
        });
        view("keyboard yaw", 184, 25);
        until("keyboard movement", () -> last.eye.z < before.z - 1);
        check(game(server, () -> server.getPlayerList().getPlayer(player).position().distanceTo(body) < 0.01),
                "keyboard moved player");
        heldFlight(server, mc);
        check(game(mc, () -> screen.keyPressed(mc.options.keyInventory.getKey().getValue(), 0, 0)
                && mc.screen != screen && mc.getCameraEntity() instanceof DroneCamera), "inventory cover");
        game(mc, () -> { mc.screen.onClose(); return true; });
        until("resume camera controls", () -> game(mc, () -> mc.screen == screen));
        game(mc, () -> screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0));
        until("escape", () -> game(mc, () -> mc.screen == null && mc.getCameraEntity() == mc.player)
                && !last.drone && !flag(status(player, key), "active"));
        log("Controls: movement + rotation, body unchanged, inventory cover and restore, Esc release");
    }

    static void arrows(MinecraftServer server, Minecraft mc) {
        var eye = last.eye;
        arrow(server, mc, "right", GLFW.GLFW_KEY_RIGHT, true, 1, 60);
        arrow(server, mc, "left", GLFW.GLFW_KEY_LEFT, true, -1, 60);
        arrow(server, mc, "down", GLFW.GLFW_KEY_DOWN, false, 1, 18);
        arrow(server, mc, "up", GLFW.GLFW_KEY_UP, false, -1, 18);
        check(last.eye.distanceTo(eye) < 0.01, "turn moved the camera");
    }

    static void streamingTurn(MinecraftServer server, Minecraft mc) {
        double start = last.eye.x;
        arrow(server, mc, "right while moving", GLFW.GLFW_KEY_RIGHT, true, 1, 60);
        check(last.eye.x > start + 32, "movement froze during rotation");
    }

    static void limit(Minecraft mc) {
        game(mc, () -> {
            mc.screen.keyPressed(GLFW.GLFW_KEY_DOWN, 0, 0);
            mc.screen.keyPressed(GLFW.GLFW_KEY_RIGHT, 0, 0);
            mc.screen.keyReleased(GLFW.GLFW_KEY_DOWN, 0, 0);
            mc.screen.keyReleased(GLFW.GLFW_KEY_RIGHT, 0, 0);
            return true;
        });
        view("yaw at pitch limit", 2, 90);
    }

    private static void arrow(MinecraftServer server, Minecraft mc, String label, int code,
                              boolean yaw, int direction, int duration) {
        var samples = new TurnSamples(yaw, direction);
        check(game(mc, () -> mc.screen.keyPressed(code, 0, 0)), label + " arrow ignored");
        try {
            long start = game(server, server::getTickCount);
            until("arrow start", () -> game(server, server::getTickCount) >= start + 4);
            game(mc, () -> turn = samples);
            long tick = game(server, server::getTickCount);
            until("held arrow " + label, () -> game(server, server::getTickCount) - tick >= duration);
        } finally {
            game(mc, () -> {
                turn = null;
                return mc.screen.keyReleased(code, 0, 0);
            });
        }
        log("Arrow " + label + " duration=" + duration + " degrees=" + samples.degrees + " frames=" + samples.frames
                + " still=" + samples.still + " backwards=" + samples.backwards + " maxStep=" + samples.largest
                + " longestMs=" + samples.longest / 1_000_000);
        double expected = (yaw ? 4 : 2) * duration;
        check(samples.frames >= duration && samples.still * 20 < samples.frames && samples.backwards == 0
                && Math.abs(samples.degrees - expected) < expected * 0.2, "stalled arrow " + label);
    }

    static void heldFlight(MinecraftServer server, Minecraft mc) {
        hold(server, mc, mc.options.keyRight, "D", 80);
    }

    static void highFlight(MinecraftServer server, Minecraft mc) {
        var body = game(mc, () -> mc.player.position());
        hold(server, mc, mc.options.keyUp, "high W", 40);
        hold(server, mc, mc.options.keyLeft, "high A", 40);
        hold(server, mc, mc.options.keyDown, "high S", 40);
        hold(server, mc, mc.options.keyRight, "high D", 40);
        check(game(mc, () -> mc.player.position().distanceTo(body) < 0.01), "high flight moved player body");
    }

    private static void hold(MinecraftServer server, Minecraft mc, KeyMapping key, String label, int duration) {
        var samples = new FlightSamples();
        var start = last.eye;
        int code = game(mc, () -> key.getKey().getValue());
        check(game(mc, () -> mc.screen.keyPressed(code, 0, 0)), label + " ignored");
        try {
            until(label + " held", () -> last.eye.distanceTo(start) >= 2.5);
            game(mc, () -> flight = samples);
            long tick = game(server, server::getTickCount);
            until("sample held " + label, () -> game(server, server::getTickCount) - tick >= duration);
        } finally {
            game(mc, () -> {
                flight = null;
                return mc.screen.keyReleased(code, 0, 0);
            });
        }
        var delta = last.eye.subtract(start);
        log("Held " + label + " over " + duration + " ticks: distance=" + samples.distance + ", frames=" + samples.frames
                + ", still=" + samples.stopped + ", longest=" + samples.longest
                + ", delta=" + delta + ", focused=" + game(mc, mc::isWindowActive));
        double along = key == mc.options.keyUp ? -delta.z : key == mc.options.keyDown ? delta.z
                : key == mc.options.keyLeft ? -delta.x : delta.x;
        check(along > duration * 0.7 && samples.distance > duration * 0.7 && samples.distance < duration
                        && samples.frames >= 30 && samples.stopped * 20 < samples.frames,
                label + " keyboard movement stalled");
    }

    static boolean loaded(DataHandle terrain, ChunkPos pos) {
        var query = new org.blackhuhu.commandsystem.util.data_object.DataObject(
                Map.of("dimension", DIM, "x", (long) pos.x, "z", (long) pos.z));
        return flag(ok(waitFor(terrain.get("read", query))), "loaded");
    }

    static void nativeTerrain(MinecraftServer server, BlockPos block) {
        var mc = Minecraft.getInstance();
        var chunk = new ChunkPos(block);
        check(game(mc, () -> mc.level.getChunkSource().getChunkNow(chunk.x, chunk.z) != null),
                "no native column at full overlap");
        view("native overhead", 180, 90);
        sample = true;
        try {
            set(server, block, Blocks.RED_CONCRETE);
            until("native red", () -> last.red > 45 && last.red > last.blue * 2 && last.red > last.green * 2);
            set(server, block, Blocks.BLUE_CONCRETE);
            until("native blue", () -> last.blue > 45 && last.blue > last.red * 2 && last.blue > last.green * 1.5);
            log("Native column with empty drone request: " + last);
        } finally {
            sample = false;
            set(server, block, Blocks.AIR);
        }
    }

    static void far(MinecraftServer server, DataObject state) {
        var game = Minecraft.getInstance();
        var target = new Vec3(value(state, "x"), value(state, "y"), value(state, "z"));
        var block = BlockPos.containing(target.add(0, -12, 0));
        var chunk = new ChunkPos(block);
        view("far top-down", 180, 90);
        check(game(game, () -> game.level.getChunkSource().getChunkNow(chunk.x, chunk.z) == null),
                "far block was in player cache");
        check(last.eye.distanceTo(target) < 0.01, "camera not at actual drone position");
        sample = true;
        try {
            set(server, block, Blocks.RED_CONCRETE);
            until("far red pixels", () -> last.red > 45 && last.red > last.blue * 2 && last.red > last.green * 2);
            var red = last;
            set(server, block, Blocks.BLUE_CONCRETE);
            until("far blue pixels", () -> last.blue > 45 && last.blue > last.red * 2 && last.blue > last.green * 1.5);
            log("Remote terrain outside vanilla cache: " + red + " -> " + last);
            var surface = block.above();
            var lamp = surface.east();
            game(server, () -> server.overworld().setBlockAndUpdate(lamp, Blocks.GLOWSTONE.defaultBlockState()));
            until("server block light", () -> game(server, () -> server.overworld().getBrightness(LightLayer.BLOCK, surface) == 14));
            until("far mesh block light", () -> game(game, () -> {
                var region = new RenderRegionCache().createRegion(game.level, SectionPos.of(surface), false);
                return region.getBrightness(LightLayer.BLOCK, surface) == 14
                        && region.getBlockState(lamp).is(Blocks.GLOWSTONE);
            }));
            game(server, () -> server.overworld().setBlockAndUpdate(lamp, Blocks.AIR.defaultBlockState()));
            until("far light removal", () -> game(game, () ->
                    new RenderRegionCache().createRegion(game.level, SectionPos.of(surface), false)
                            .getBrightness(LightLayer.BLOCK, surface) == 0));
            log("Remote mesh block light updated to 14 and returned to 0");
        } catch (AssertionError failed) { throw new AssertionError("target " + block + " frame " + last, failed); }
        finally { sample = false; }
    }

    private static double value(DataObject state, String name) {
        return state.get(name).orElseThrow().toJava(Double.class);
    }

    private static void set(MinecraftServer server, BlockPos center, Block block) {
        game(server, () -> {
            var level = server.overworld();
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++)
                check(level.setBlockAndUpdate(center.offset(dx, 0, dz), block.defaultBlockState()), "remote paint");
            return true;
        });
    }
}
