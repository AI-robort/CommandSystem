package org.blackhuhu.commandsystem.dashboard;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.*;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.auto_register.custom_gui_setting.CustomGuiSettingFiles;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.subsystem.database.cache.BakeMonitor;
import org.blackhuhu.commandsystem.subsystem.database.cache.CacheImpl;

/** 只消费当前客户端的烘焙快照。后台通知只置脏，游戏刻更新数据，渲染帧只绘制。 */
@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class BakeProgressHud {
    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(Commandsystem.MODID, "bake_progress");
    private static final int HOLD_MS = 400;
    private static final int FADE_MS = 450;
    private static final int WIDTH = 202;
    private static final int HEIGHT = 39;
    private static BakeMonitor source;
    private static DirtyMarkTransfer changed;
    private static BakeMonitor.Snapshot snapshot;
    private static long finishedAt;
    private static int top;

    private BakeProgressHud() {}

    @SubscribeEvent
    private static void register(RegisterGuiLayersEvent event) {
        event.registerAbove(VanillaGuiLayers.BOSS_OVERLAY, ID, (graphics, tick) -> draw(graphics));
    }

    @SubscribeEvent
    private static void startFrame(RenderGuiEvent.Pre event) { top = 6; }

    @SubscribeEvent
    private static void bossBar(CustomizeGuiOverlayEvent.BossEventProgress event) {
        top = Math.max(top, event.getY() + Math.max(10, event.getIncrement() - 6));
    }

    @SubscribeEvent
    private static void logout(ClientPlayerNetworkEvent.LoggingOut event) { clear(); }

    private static void clear() {
        source = null;
        changed = null;
        snapshot = null;
        finishedAt = 0;
    }

    @SubscribeEvent
    private static void tick(ClientTickEvent.Post event) {
        var game = Minecraft.getInstance();
        if (!game.isRunning() || game.level == null || game.player == null || !(DatabaseNetwork.client().cache() instanceof CacheImpl cache)) {
            clear();
            return;
        }
        if (source != cache.monitor()) {
            clear();
            source = cache.monitor();
            changed = new DirtyMarkTransfer();
            var initial = source.read(changed);
            if (initial.running()) snapshot = initial;
        }
        long now = Util.getMillis();
        if (changed.markClean()) {
            var next = source.read(changed);
            if (next.running()) {
                snapshot = next;
                finishedAt = 0;
            } else if (next.total() > 0) {
                // 两次游戏刻之间完成的真实计算也保留一次完成提示。
                snapshot = next;
                finishedAt = now;
            } else {
                snapshot = null;
                finishedAt = 0;
            }
        }
        if (finishedAt != 0 && now - finishedAt >= HOLD_MS + FADE_MS) {
            snapshot = null;
            finishedAt = 0;
        }
    }

    private static String moduleName(String key) {
        return switch (key) {
            case CustomGuiSettingFiles.KEY -> Component.translatable("hud.commandsystem.bake.config").getString();
            case ControlPack.KEY -> Component.translatable("hud.commandsystem.bake.control_pack").getString();
            case "cache" -> Component.translatable("hud.commandsystem.bake.cache").getString();
            default -> key;
        };
    }

    private static void draw(GuiGraphics graphics) {
        var game = Minecraft.getInstance();
        var progress = snapshot;
        if (progress == null || game.options.hideGui || game.level == null || game.player == null) return;
        long elapsed = finishedAt == 0 ? 0L : Math.max(0L, Util.getMillis() - finishedAt - HOLD_MS);
        if (elapsed >= FADE_MS) return;
        int alpha = (int) (255 * (FADE_MS - elapsed) / FADE_MS);
        if (alpha < 4) return; // 原生字体将接近透明的颜色视作未指定 alpha。
        int width = Math.min(WIDTH, graphics.guiWidth() - 12);
        if (width < 80 || top + HEIGHT > graphics.guiHeight()) return;
        int x = (graphics.guiWidth() - width) / 2, y = top;
        int left = x + 9, right = x + width - 9;
        int filled = (int) ((right - left) * progress.completed() / progress.total());
        int percent = (int) (100L * progress.completed() / progress.total());
        int fg = alpha << 24 | 0xedf5fa, accent = alpha << 24 | 0x70dfbd;
        graphics.fill(x, y, x + width, y + HEIGHT, (alpha * 9 / 10) << 24 | 0x101c29);
        graphics.fill(left, y + 17, right, y + 21, alpha << 24 | 0x304a5f);
        if (filled > 0) graphics.fill(left, y + 17, left + filled, y + 21, accent);
        String title = Component.translatable(progress.running()
                ? "hud.commandsystem.bake.active" : "hud.commandsystem.bake.finished").getString();
        row(graphics, game.font, left, right, y + 5, title, percent + "%", fg, accent);

        var modules = progress.modules();
        String label = modules.isEmpty() ? "" : moduleName(modules.getFirst());
        if (modules.size() > 1) label += "  +" + (modules.size() - 1);
        row(graphics, game.font, left, right, y + 26, label, progress.completed() + " / " + progress.total(),
                alpha << 24 | 0xadc4d5, fg);
    }

    private static void row(GuiGraphics graphics, Font font, int left, int right, int y,
                            String label, String value, int color, int numberColor) {
        int numberX = right - font.width(value);
        int available = numberX - left - 6;
        if (font.width(label) > available) {
            label = font.plainSubstrByWidth(label, Math.max(0, available - font.width("…"))) + "…";
        }
        graphics.drawString(font, label, left, y, color, false);
        graphics.drawString(font, value, numberX, y, numberColor, false);
    }
}
