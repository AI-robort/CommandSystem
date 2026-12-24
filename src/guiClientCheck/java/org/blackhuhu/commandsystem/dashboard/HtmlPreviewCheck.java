package org.blackhuhu.commandsystem.dashboard;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.util.FormattedCharSequence;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.blackhuhu.commandsystem.api.gui_vm.OperationFrame;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderArea;
import org.blackhuhu.commandsystem.api.subsystem.html.render.VirtualNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlRef;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.subsystem.html.HtmlRegistryImpl;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.blackhuhu.commandsystem.dashboard.GuiFileCheck.log;

/** 只写本轮隔离世界下的测试目录。按正式按键打开，核对发布视图和实际转交给游戏的绘制调用。 */
final class HtmlPreviewCheck {
    private static final Path DIR = Path.of("config/command_system/custom_gui_setting");
    private static final long HOLD = TimeUnit.SECONDS.toNanos(Integer.getInteger("commandsystem.htmlPreviewSeconds", 0));
    private static final String DEMO = """
            <import path="layout.css"/>
            <template>
              <col id="stage">
                <col id="panel">
                  <row id="header">
                    <text id="brand" text="COMMAND SYSTEM    /    HTML"/>
                    <text id="badge" text="LIVE"/>
                  </row>
                  <text id="title" text="组件排布预览"/>
                  <row id="cards">
                    <col class="card" id="one">
                      <div class="rule"/>
                      <text class="label" text="01    ROW"/>
                      <text class="name" text="横向排列"/>
                      <text class="desc" text="父节点分配宽度，两列平分剩余空间。"/>
                    </col>
                    <div id="hidden"><text text="hidden"/></div>
                    <col class="card" id="two">
                      <div class="rule"/>
                      <text class="label" text="02    COL"/>
                      <text class="name" text="纵向排列"/>
                      <text class="desc" text="文字自动换行，后续节点跟随内容下移。"/>
                    </col>
                  </row>
                  <row id="footer">
                    <text text="div    /    text    /    row    /    col"/>
                    <text id="esc" text="Esc  关闭"/>
                  </row>
                </col>
              </col>
            </template>
            """;
    private static final String CSS = """
            #stage { height: 100%; align-items: center; justify-content: center; }
            #panel { width: 300px; max-width: 96%; background: #102030; border-color: #426178;
                     border-width: 1px; padding: 14px; gap: 8px; color: #f2f8ff; }
            #header { align-items: center; color: #80e2c6; }
            #brand { font-size: 9px; }
            #badge { width: 34px; height: 13px; background-color: #183e43; text-align: center; }
            #title { font-size: 17px; text-shadow: true; margin-bottom: 3px; }
            #cards { gap: 10px; align-items: stretch; }
            #hidden { display: none; width: 200px; margin: 19px; }
            .card { background: #1a3045; padding: 10px; gap: 6px; }
            .rule { width: 21px; height: 2px; background-color: #80e2c6; }
            .label { color: #80e2c6; }
            #two > .rule { background: #ffc078; }
            #two .label { color: #ffc078; }
            .name { font-size: 13px; }
            .desc { font-size: 10px; color: #c1d5e7; line-height: 14px; }
            #footer { color: #92b2c8; margin-top: 3px; }
            #esc { width: 68px; text-align: right; }
            """;

    private record Draw(String text, float x, float y, float scale, int color, boolean shadow, int sequence) {}
    private record Fill(RenderArea area, int color, int sequence) {}
    private record Input(String getKey, DataObject getData) implements OperationFrame {}
    private final List<Draw> text = new ArrayList<>();
    private final List<Fill> rectangles = new ArrayList<>();
    private final KeyMapping key;
    private HtmlPreviewScreen screen;
    private HtmlRef page;
    private HtmlRef.View valid;
    private String original;
    private int step, frames, lastChange, sequence;
    private long holdUntil;
    private int width;

    HtmlPreviewCheck() {
        var registry = HtmlRegistryImpl.getInstance();
        check(registry.components().keys().containsAll(List.of("div", "row", "col", "text")), "缺少内置组件");
        check(ClientManager.getInstance().getRegistry().fileRegistry().has("custom_gui_setting"), "未登记界面目录");
        key = Arrays.stream(Minecraft.getInstance().options.keyMappings)
                .filter(k -> k.getName().equals("key.commandsystem.html_preview")).findFirst().orElseThrow();
        check(key.getKey().getValue() == GLFW.GLFW_KEY_H, "HTML 预览默认按键错误");
        KeyMapping.click(key.getKey());
    }

    void render(HtmlPreviewScreen target, ScreenEvent.Render.Pre event) {
        event.setCanceled(true);
        frames++;
        text.clear();
        rectangles.clear();
        sequence = 0;
        var graphics = new GuiGraphics(Minecraft.getInstance(), event.getGuiGraphics().bufferSource()) {
            @Override public void fill(int x, int y, int right, int bottom, int color) {
                rectangles.add(new Fill(new RenderArea(x, y, right - x, bottom - y), color, sequence++));
                super.fill(x, y, right, bottom, color);
            }
            @Override public int drawString(Font font, FormattedCharSequence line, float x, float y, int color, boolean shadow) {
                var str = new StringBuilder();
                line.accept((pos, style, point) -> { str.appendCodePoint(point); return true; });
                var pose = pose().last().pose();
                text.add(new Draw(str.toString(), pose.m30() + x * pose.m00(), pose.m31() + y * pose.m11(),
                        pose.m00(), color, shadow, sequence++));
                return super.drawString(font, line, x, y, color, shadow);
            }
        };
        target.renderWithTooltip(graphics, event.getMouseX(), event.getMouseY(), event.getPartialTick());
        check(graphics.pose().last().pose().m00() == 1 && graphics.containsPointInScissor(0, 0), "预览泄漏绘制状态");
    }

    private Draw drawn(String label) {
        return text.stream().filter(line -> line.text.equals(label)).findFirst().orElseThrow(
                () -> new AssertionError("没有绘制 " + label + " / " + text));
    }

    private Fill background(int color) {
        return rectangles.stream().filter(item -> item.color == color).findFirst().orElseThrow(
                () -> new AssertionError("缺少填充 " + Integer.toHexString(color) + " / " + rectangles));
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    boolean tick(Minecraft game) throws IOException {
        if (!(game.screen instanceof HtmlPreviewScreen target)) return false;
        if (screen == null || step == 8) {
            screen = target;
            page = target.page();
        }
        check(screen == target && page == target.page(), "热刷新重建了页面");
        if (step != 6 && step != 7 && page.getLastError().isPresent())
            throw new AssertionError("HTML 步骤 " + step, page.getLastError().orElseThrow());
        if (page.getView().isEmpty() || frames == lastChange) return false;
        var view = page.getView().orElseThrow();
        var root = view.getRoots().getFirst();
        var html = DIR.resolve("packs.html");
        var style = DIR.resolve("packs.css");
        switch (step) {
            case 0 -> {
                var title = root.children().getFirst();
                var heading = drawn("控制包选择");
                var fill = background(0xff152633);
                width = screen.width;
                check(root.getScreenArea().equals(new RenderArea(0, 0, width, 47))
                        && fill.area.equals(root.getScreenArea()), "背景几何错误 " + root.getScreenArea());
                check(title.getScreenArea().equals(new RenderArea(12, 12, width - 24, 15))
                        && root.children().getLast().getScreenArea().y() == 35, "内外边距或字号错误");
                check(heading.x == 12 && heading.y == 12 && Math.abs(heading.scale * game.font.lineHeight - 15) < .01
                        && heading.color == 0xffe6f5ff && heading.sequence > fill.sequence, "标题样式错误 " + heading);
                check(view.hitTest(12, 12).orElseThrow() == title && view.hitTest(11, 12).orElseThrow() == root
                        && view.hitTest(12, 47).isEmpty(), "内容区命中错误");
                original = Files.readString(style);
                log("H opened packs.html, native title at 12,12 size 15 color #e6f5ff, background #152633 "
                        + width + "x47. Preview ready");
                holdUntil = System.nanoTime() + HOLD;
            }
            case 1 -> {
                if (System.nanoTime() < holdUntil) return false;
                Files.writeString(style, original.replace("15px", "19px").replace("#152633", "#302b50"));
            }
            case 2 -> {
                if (root.getScreenArea().h() != 51) return false;
                check(background(0xff302b50).area.h() == 51 && drawn("控制包选择").scale > 2, "热改字号或背景无效");
                log("Same Screen reloaded packs.css with new height 51, inherited text and paint order verified");
                Files.writeString(DIR.resolve("layout.css"), CSS);
                Files.writeString(html, DEMO);
            }
            case 3 -> {
                if (root.getFileNode().getTag().equals("div")) return false;
                verifyColumns(root);
                log("Demo ready. Two 130px columns, nested text, 10px gap, hidden item, borders and wrapping verified");
                holdUntil = System.nanoTime() + HOLD;
            }
            case 4 -> {
                if (System.nanoTime() < holdUntil) return false;
                Files.writeString(DIR.resolve("layout.css"), CSS + "\n#panel { width: 220px; }");
            }
            case 5 -> {
                var panel = root.children().getFirst();
                if (panel.getArea().w() != 220) return false;
                var cards = panel.children().get(2);
                var card = cards.children().getFirst();
                check(card.getArea().w() == 90 && card.children().getLast().getArea().h() >= 42
                        && panel.children().getLast().getArea().y() == cards.getArea().y() + cards.getArea().h() + 11,
                        "窄行文字重排没有推动底栏");
                log("Narrowed both columns to 90px, Chinese wraps and pushes the footer down");
                valid = view;
                Files.writeString(DIR.resolve("layout.css"), CSS + "\n#panel { padding: wrong; }");
            }
            case 6 -> {
                if (page.getLastError().isEmpty()) return false;
                check(view == valid, "错误 CSS 覆盖了旧画面");
                Files.writeString(DIR.resolve("layout.css"), CSS);
            }
            case 7 -> {
                if (page.getLastError().isPresent() || view == valid) return false;
                verifyColumns(root);
                check(screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0) && page.isClosed(), "Esc 没有释放页面");
                KeyMapping.click(key.getKey());
            }
            case 8 -> {
                verifyColumns(root);
                Files.writeString(html, """
                        <lua>count = 12</lua>
                        <template>
                          <row width="200px">
                            <text min-width="130px" text:="count" grow:="count = count + 1"/>
                            <text max-width="80px" white-space="nowrap" text-overflow="ellipsis"
                                  text="很长的一段文字应当被截断"/>
                          </row>
                          <div width="220px" style="padding-left: 32px; background: red" padding="3px 10px"
                               background-color="#335577">
                            <text width="50%" text="居中" text-align="center" height="18px"/>
                          </div>
                        </template>
                        """);
            }
            case 9 -> {
                if (view.getRoots().size() != 2) return false;
                var bound = root.children().getFirst();
                var clipped = root.children().getLast();
                check(bound.getArea().w() == 130 && clipped.getArea().w() == 70
                        && clipped.getArea().x() == 130 && clipped.getArea().h() == 9, "混合最小与最大宽度错误");
                check(text.stream().anyMatch(line -> line.text.endsWith("...")), "单行省略未生效");
                var box = view.getRoots().getLast();
                var centered = box.children().getFirst();
                check(centered.getScreenArea().equals(new RenderArea(10, 12, 100, 18))
                        && Math.abs(drawn("居中").x - (60 - game.font.width("居中") / 2f)) < .01, "简写覆盖、百分比或居中错误");
                check(rectangles.stream().noneMatch(fill -> fill.color == 0xffff0000)
                        && background(0xff335577).area.equals(box.getScreenArea()), "背景简写重复绘制");
                check(drawn("12").x == 0 && bound.triggerOperation(new Input("grow", null)), "文字绑定或嵌入事件未接入");
            }
            case 10 -> {
                if (text.stream().noneMatch(line -> line.text.equals("13"))) return false;
                log("Mixed min/max widths, percentage, shorthand override, centering, ellipsis and Lua text 12 -> 13 verified");
                check(screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0) && page.isClosed(), "重开后未释放");
                log("Invalid CSS kept the old view, repair recovered, Esc closed, H reopened. Frames = " + frames);
                return true;
            }
            default -> throw new AssertionError("未知步骤 " + step);
        }
        lastChange = frames;
        step++;
        return false;
    }

    private void verifyColumns(VirtualNode root) {
        var panel = root.children().getFirst();
        var cards = panel.children().get(2);
        var left = cards.children().getFirst();
        var hidden = cards.children().get(1);
        var right = cards.children().getLast();
        check(panel.getArea().w() == 300 && panel.getArea().x() == (width - 300) / 2, "父节点水平居中错误");
        check(left.getArea().w() == 130 && right.getArea().w() == 130 && left.getArea().h() == right.getArea().h()
                && right.getScreenArea().x() - left.getScreenArea().x() == 140, "列宽或间距错误");
        check(hidden.getVisibleArea().h() == 0 && hidden.children().getFirst().getVisibleArea().w() == 0
                && text.stream().noneMatch(line -> line.text.equals("hidden")), "隐藏项仍显示或占位");
        check(drawn("组件排布预览").shadow && drawn("横向排列").color == 0xfff2f8ff
                && drawn("02 COL").color == 0xffffc078, "多层样式错误");
        check(background(0xff183e43).sequence < drawn("LIVE").sequence, "背景盖住了文字");
    }
}
