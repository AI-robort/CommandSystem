package org.blackhuhu.commandsystem.gui_vm;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.GuiRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.subsystem.html.HtmlRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.html.tree.IncrementalPageCheck;
import org.blackhuhu.commandsystem.util.data_object.DataObject;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.blackhuhu.commandsystem.gui_vm.GuiProbe.check;
import static org.blackhuhu.commandsystem.gui_vm.GuiProbe.expect;

@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class GuiClientCheck {
    private static final String REPORT = System.getProperty("commandsystem.guiCheck");
    private static final long START = System.nanoTime();
    private static CheckScreen screen;
    private static boolean done;

    private record Frame(GuiGraphics getGuiGraphics, int getMouseX, int getMouseY,
                         float getPartialTick) implements RenderFrame {
        @Override public int getScreenWidth() { return getGuiGraphics.guiWidth(); }
        @Override public int getScreenHeight() { return getGuiGraphics.guiHeight(); }
    }

    private static final class CheckScreen extends Screen {
        final GuiRegistry registry = GuiRegistryImpl.getInstance();
        final GuiProbe first = new GuiProbe("left", "right");
        final GuiProbe second = new GuiProbe("right", "left");
        final HtmlProbe html;
        final HtmlPageScenario pages;
        final InputScenario input;
        HtmlLuaScenario scripts;
        IncrementalPageCheck incremental;
        final CompletableFuture<Void> wrongThread;
        CompletableFuture<Void> mail;
        Throwable failure;
        int frames;

        CheckScreen() throws IOException {
            super(Component.literal("GuiVM check"));
            var data = new DataObject();
            check(registry == GuiRegistryImpl.getInstance(), "客户端注册表应为单例");
            registry.registerFactory("right", 0, GuiProbe.Right.class);
            expect(IllegalArgumentException.class, () -> registry.registerFactory(" ", 0, GuiProbe.Right.class));
            expect(IllegalArgumentException.class, () -> registry.registerFactory("base", 0, GuiProbe.Right.class));
            expect(IllegalArgumentException.class, () -> registry.registerFactory("bad", 0, RenderLayer.Factory.class));
            expect(IllegalArgumentException.class, () -> registry.registerFactory("noarg", 0, GuiProbe.NoDefault.class));
            expect(IllegalArgumentException.class, () -> registry.create(List.of("left", "base", "left"), data));
            expect(IllegalArgumentException.class, () -> registry.create(List.of("left", " "), data));
            expect(IllegalArgumentException.class, () -> registry.create(List.of("left", "unknown"), data));
            wrongThread = CompletableFuture.runAsync(() ->
                    expect(IllegalStateException.class, () -> registry.create(List.of(), data)), Thread::startVirtualThread);
            check(GuiProbe.factories == 0 && GuiProbe.layers == 0, "仅登记或请求无效层时触发了构造");
            first.build(registry);
            second.build(registry);
            check(GuiProbe.factories == 3 && GuiProbe.layers == 6, "工厂未共享或层被重复使用");
            html = new HtmlProbe(registry);
            pages = new HtmlPageScenario(registry);
            input = new InputScenario(registry);
        }

        @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            if (failure != null || incremental != null && incremental.done()) return;
            try {
                if (mail != null && !mail.isDone()) return;
                if (mail != null) mail.join();
                var frame = new Frame(graphics, mouseX, mouseY, partialTick);
                check(frame.getScreenWidth() == width && frame.getScreenHeight() == height, "屏幕坐标不一致");
                if (frames < 3) {
                    first.draw(frame);
                    second.draw(frame);
                }
                html.draw(frame);
                if (!input.done()) input.draw(frame);
                else if (!pages.done()) pages.draw(frame);
                else if (scripts == null || !scripts.done()) {
                    if (scripts == null) scripts = new HtmlLuaScenario(registry);
                    scripts.draw(frame);
                } else {
                    if (incremental == null) incremental = new IncrementalPageCheck();
                    incremental.draw(frame);
                }
                if (frames == 0) mail = GuiProbe.sendFromLua(first, second);
                frames++;
            } catch (Throwable error) {
                failure = error;
            }
        }
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        if (REPORT == null || done) return;
        var game = Minecraft.getInstance();
        try {
            check(System.nanoTime() - START < TimeUnit.SECONDS.toNanos(100),
                    "等待客户端绘制超时 " + (screen == null ? "title" :
                            !screen.input.done() ? screen.input.status() : screen.incremental != null ? screen.incremental.status() :
                            screen.scripts == null ? screen.pages.status() : screen.scripts.status()));
            if (screen == null) {
                if (!(game.screen instanceof TitleScreen) || game.getOverlay() != null) return;
                screen = new CheckScreen();
                game.setScreen(screen);
                return;
            }
            if (screen.failure != null) throw screen.failure;
            if (screen.frames < 3 || !screen.wrongThread.isDone() || screen.incremental == null || !screen.incremental.done()) return;
            screen.wrongThread.join();
            check(GuiProbe.factories == 3 && GuiProbe.layers == 6, "绘制时重新创建了工厂或层");
            GuiProbe.checkRollback(screen.registry);
            GuiProbe.checkRetry(screen.registry);
            screen.first.checkClosed();
            screen.second.checkClosed();
            screen.html.close();
            done = true;
            game.stop();
            expect(IllegalStateException.class, GuiRegistryImpl::getInstance);
            expect(IllegalStateException.class, HtmlRegistryImpl::getInstance);
            expect(IllegalStateException.class, () -> screen.registry.create(List.of(), new DataObject()));
            report("FML versions 1.10 over 1.9, manual registration, duplicate/blank/unknown keys, render thread checked\n"
                    + "Two VMs, 3 factories and 6 distinct layers reused over 3 Screen frames\n"
                    + "Stable order, mail before render, same-frame up, next-frame down, expiry, FIFO and top-only input\n"
                    + "Gesture bridge: top only, press/release, chord, wheel, drag, single/double, hold, cancellation and rebind passed\n"
                    + "Two Lua Refs sent async mail through a shared import, isolated UI delivery, copy, invalid arguments and closed senders verified\n"
                    + "HTML four independent tables, versioned metadata, phase/order/key sorting, lazy factories, "
                    + "exact layer lookup, rollback and isolated pages over "
                    + screen.frames + " frames verified\n"
                    + screen.pages.status() + "\n"
                    + screen.scripts.status() + "\n"
                    + screen.incremental.status() + "\n"
                    + "Incomplete VM blocked, reverse rollback, lazy factory retry, reuse and shutdown verified\nPASS");
        } catch (Throwable failure) {
            done = true;
            failure.printStackTrace();
            report("FAIL: " + failure);
            game.stop();
        }
    }

    private static void report(String line) {
        try { Files.writeString(Path.of(REPORT), line + "\n"); }
        catch (IOException error) { throw new UncheckedIOException(error); }
    }
}
