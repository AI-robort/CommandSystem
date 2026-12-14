package org.blackhuhu.commandsystem.auto_register.database.test;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.auto_register.custom_gui_setting.CustomGuiSettingFiles;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** 由真实缓存执行两个声明和一个按需文件烘焙。闸门只控制计算结束的时机。 */
public final class BakeHudGameCheck implements AutoCloseable {
    private static final ResourceLocation LAYER = ResourceLocation.fromNamespaceAndPath(Commandsystem.MODID, "bake_progress");
    private static final String MODULE = "bake_test";
    private static final String PATH = CustomGuiSettingFiles.KEY + ":main.html";
    private static final CompletableFuture<Integer> FIRST = new CompletableFuture<>();
    private static final CompletableFuture<Integer> SECOND = new CompletableFuture<>();
    private static final CompletableFuture<Void> FINISH = new CompletableFuture<>();

    private record Source(CompletableFuture<Integer> gate, Stamp stamp) implements Cache.Source<Integer> {
        @Override public CompletionStage<Integer> load(Stamp expected) { return gate; }
    }

    @Version("1")
    @RegisterDatabase(key = MODULE, side = Side.CLIENT)
    public static final class Recipes extends TestDatabase {
        @Bake private CompletionStage<Void> first(Cache cache) {
            return cache.bake(new Source(FIRST, new ProducerStamp()), n -> n * 2).thenAccept(n -> {});
        }
        @Bake private CompletionStage<Void> second(Cache cache) {
            return cache.bake(new Source(SECOND, new ProducerStamp()), n -> n + 1).thenAccept(n -> {});
        }
    }

    private final AtomicInteger calls = new AtomicInteger();
    private final Cache.Baker<FileSource.Snapshot,Integer> recipe = file -> {
        calls.incrementAndGet();
        FINISH.get(30, TimeUnit.SECONDS);
        return file.bytes().length;
    };

    /** 在实际 HUD 图层的 Post 事件中复用该图层，记录画笔收到的矩形与文字。 */
    private static final class Probe extends GuiGraphics {
        final List<String> text = new ArrayList<>();
        int track, fill, alpha, center;
        Probe(Minecraft game) { super(game, game.renderBuffers().bufferSource()); }
        @Override public void fill(int x, int y, int right, int bottom, int color) {
            if (bottom - y != 4) return;
            if (track == 0) {
                track = right - x;
                center = x + right;
            } else fill = right - x;
        }
        @Override public int drawString(Font font, String value, int x, int y, int color, boolean shadow) {
            text.add(value);
            alpha = color >>> 24;
            return x + font.width(value);
        }
    }

    private final Consumer<String> log;
    private CompletableFuture<Integer> work, joined, hit;
    private Probe frame;
    private int step, ticks, blankFrames;
    private boolean fading;
    private Throwable renderFailure;

    BakeHudGameCheck(Consumer<String> log) { this.log = log; }

    void observe(RenderGuiLayerEvent.Post event) {
        if (!event.getName().equals(LAYER)) return;
        try {
            frame = new Probe(Minecraft.getInstance());
            event.getLayer().render(frame, event.getPartialTick());
            if (frame.text.contains("100%") && frame.alpha > 0 && frame.alpha < 255) fading = true;
        } catch (Throwable error) { renderFailure = error; }
    }

    boolean tick() {
        if (renderFailure != null) throw new AssertionError("HUD 绘制失败", renderFailure);
        if (++ticks > 300) throw new AssertionError("HUD 超时 " + step + " " + (frame == null ? "未绘制" : frame.text));
        if (frame == null) return false;
        var database = DatabaseNetwork.client();
        switch (step) {
            case 0 -> {
                if (!frame.text.isEmpty()) return false;
                database.get(MODULE, Module.class).orElseThrow();
            }
            case 1 -> {
                if (!matches(0, 2)) return false;
                check(frame.text.contains(MODULE), "缺少模块名称");
                work = database.bakeFile(PATH, recipe, null).toCompletableFuture();
                joined = database.bakeFile(PATH, recipe, null).toCompletableFuture();
            }
            case 2 -> {
                if (!matches(0, 3) || calls.get() == 0) return false;
                check(frame.text.contains(MODULE + "  +1"), "多模块未合并");
                FIRST.complete(2);
            }
            case 3 -> {
                if (!matches(1, 3)) return false;
                SECOND.complete(3);
            }
            case 4 -> {
                if (!matches(2, 3)) return false;
                check(database.bakeProgress(MODULE).isEmpty() && database.bakeProgress(CustomGuiSettingFiles.KEY).isPresent()
                        && database.bakeProgress("command_system").isEmpty(),
                        "已结束的模块或在途文件的状态不符");
                FINISH.complete(null);
            }
            case 5 -> {
                if (!matches(3, 3) || !work.isDone() || !joined.isDone()) return false;
                check(work.join() > 0 && work.join().equals(joined.join()) && calls.get() == 1, "同一产物重复计算");
            }
            case 6 -> {
                if (!frame.text.isEmpty()) return false;
                check(fading, "未观察到完成后的淡出");
                hit = database.bakeFile(PATH, recipe, null).toCompletableFuture();
            }
            case 7 -> {
                check(frame.text.isEmpty() && frame.track == 0 && calls.get() == 1, "命中缓存后重复烘焙或显示了进度");
                if (!hit.isDone() || ++blankFrames < 8) return false;
                check(hit.join().equals(work.join()), "命中缓存返回值错误");
                log.accept("BAKE_HUD fade=true hidden=true shared=true cacheHitSilent=true");
                return true;
            }
        }
        ticks = 0;
        step++;
        return false;
    }

    private boolean matches(int count, int total) {
        if (!frame.text.contains(count + " / " + total)) return false;
        check(frame.text.contains((count * 100 / total) + "%") && frame.track > 0
                && Math.abs(frame.center - frame.guiWidth()) <= 1 && frame.fill == frame.track * count / total,
                "HUD 位置、进度文字或填充宽度不符 " + frame.text);
        log.accept("BAKE_HUD progress=" + count + "/" + total + " fill=" + frame.fill + "/" + frame.track
                + " centered=true labels=" + frame.text);
        return true;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
    @Override public void close() {
        FIRST.complete(2);
        SECOND.complete(3);
        FINISH.complete(null);
    }
}
