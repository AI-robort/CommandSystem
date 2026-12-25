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
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlRef;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs;
import org.blackhuhu.commandsystem.subsystem.html.HtmlRegistryImpl;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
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
    private ControlPackScreen screen;
    private SelectorScenario selector = new SelectorScenario();
    private HtmlRef page;
    private HtmlRef.View valid;
    private String original;
    private int step, frames, lastChange, sequence;
    private long holdUntil;
    private long rowA, rowB;
    private DataHandle gestures;
    private CompletableFuture<DataObject> lookup;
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

    void render(ControlPackScreen target, ScreenEvent.Render.Pre event) {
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
        if (step == 11) {
            check(game.screen == null && !page.isClosed(), "隐藏的脚本页面未保留");
            var count = page.getView().orElseThrow().getRoots().getFirst().children().getFirst().get("text", String.class);
            if (!"14".equals(count.orElse(""))) return false;
            KeyMapping.click(key.getKey());
            step++;
            return false;
        }
        if (selector != null) {
            if (!selector.tick(game, key, label -> text.stream().anyMatch(line -> line.text.equals(label)))) return false;
            selector = null;
        }
        if (!(game.screen instanceof ControlPackScreen target)) return false;
        var active = HtmlRegistryImpl.getInstance().getRef(ControlPackScreen.getGuiVM()).orElseThrow();
        if (screen == null || step == 8 || step == 12) {
            screen = target;
            if (page == null) page = active;
        }
        check(screen == target && page == active, "热刷新重建了页面");
        if (step != 6 && step != 7 && step != 15 && step != 16 && page.getLastError().isPresent())
            throw new AssertionError("HTML 步骤 " + step, page.getLastError().orElseThrow());
        if (page.getView().isEmpty() || frames == lastChange) return false;
        var view = page.getView().orElseThrow();
        var root = view.getRoots().getFirst();
        var html = DIR.resolve("packs.html");
        var style = DIR.resolve("packs.css");
        switch (step) {
            case 0 -> {
                var list = SelectorScenario.find(root, "packs");
                if (list == null || list.children().isEmpty()) return false;
                check(SelectorScenario.find(root, "preview").get("text", String.class).orElseThrow().equals("当前控制包"),
                        "确认后未显示真实选择");
                var title = SelectorScenario.find(root, "title");
                var bounds = title.getScreenArea();
                var panel = SelectorScenario.find(root, "panel").getScreenArea();
                var heading = drawn("控制包选择");
                var fill = background(0xff101d2b);
                width = screen.width;
                check(root.getScreenArea().equals(new RenderArea(0, 0, width, screen.height)) && fill.area.equals(panel)
                        && panel.x() == (width - panel.w()) / 2, "控制包面板没有居中 " + panel);
                check(heading.x == bounds.x() && heading.y == bounds.y() && Math.abs(heading.scale * game.font.lineHeight - 15) < .01
                        && heading.color == 0xffe6f5ff && heading.sequence > fill.sequence, "标题样式错误 " + heading);
                check(view.hitTest(bounds.x(), bounds.y()).orElseThrow() == title, "标题命中错误");
                original = Files.readString(style);
                log("H reopened the selector, confirmed detail, native heading and panel " + panel + ". Preview ready");
                holdUntil = System.nanoTime() + HOLD;
            }
            case 1 -> {
                if (System.nanoTime() < holdUntil) return false;
                Files.writeString(style, original.replace("font-size: 15px", "font-size: 19px").replace("#101d2b", "#302b50"));
            }
            case 2 -> {
                if (rectangles.stream().noneMatch(fill -> fill.color == 0xff302b50)) return false;
                check(background(0xff302b50).area.equals(SelectorScenario.find(root, "panel").getScreenArea()) && drawn("控制包选择").scale > 2, "热改字号或背景无效");
                log("Same Screen reloaded packs.css with 19px heading, inherited text and paint order verified");
                Files.writeString(DIR.resolve("layout.css"), CSS);
                Files.writeString(html, DEMO);
            }
            case 3 -> {
                if (!"stage".equals(root.getFileNode().getAttributes().get("id"))) return false;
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
                check(screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0) && !page.isClosed(), "Esc 不应释放常驻页面");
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
                check(screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0) && !page.isClosed(), "关闭窗口不应释放页面");
                // 直接调用既有嵌入入口，隐藏窗口没有键盘或鼠标操作帧。
                root.children().getFirst().getOperations().get("grow")
                        .call(new org.blackhuhu.commandsystem.util.data_object.DataObject());
            }
            case 12 -> {
                check(drawn("14").x == 0, "后台更新或重开时 Lua 私有值丢失");
                log("Same Lua Ref changed 13 -> 14 while hidden, reopening displayed 14");
                Files.writeString(html, """
                        <template><col id="loop">
                            <text each="entries" text="{{index}} {{key}} {{item.name}}"/>
                        </col></template>
                        """);
                page.submit(rows("a", "b"));
            }
            case 13 -> {
                if (!"loop".equals(root.getFileNode().getAttributes().get("id")) || root.children().size() != 2) return false;
                rowA = root.children().getFirst().getInstanceId();
                rowB = root.children().getLast().getInstanceId();
                drawn("1 a A");
                page.submit(rows("b", "a"));
            }
            case 14 -> {
                if (root.children().getFirst().getInstanceId() != rowB) return false;
                check(root.children().getLast().getInstanceId() == rowA, "each 重排改变稳定 ID");
                drawn("2 a A");
                valid = view;
                page.submit(rows("b", "b"));
            }
            case 15 -> {
                if (page.getLastError().isEmpty()) return false;
                check(view == valid, "重复行键覆盖了之前的完整列表");
                page.submit(BuiltinCodecs.fromMap(DataObjectTypeRegister.shared(),
                        Map.of("entries", Map.of("fixed", Map.of("name", "Map")))));
            }
            case 16 -> {
                if (page.getLastError().isPresent() || root.children().size() != 1) return false;
                drawn("1 fixed Map");
                page.submit(rows());
            }
            case 17 -> {
                if (!root.children().isEmpty()) return false;
                log("each: list, stable reorder, duplicate rejected, object keys and empty list passed. Frames = " + frames);
                Files.writeString(html, """
                        <lua>
                          hits = 0
                          function pressed(data)
                            assert(data.gesture == "onclick" and data.x == 5 and data.y == 5)
                            assert(data.type == "short" and data.phase == "END")
                            hits = hits + 1
                          end
                        </lua>
                        <template>
                          <col id="input" width="120px" height="50px" onclick:="hits = -100">
                            <text height="20px" text:="hits" onclick:="pressed(data)"/>
                            <text height="20px" text="父节点接收"/>
                          </col>
                        </template>
                        """);
                gestures = ClientManager.getInstance().call("commandsystem:gestures",
                        new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("build", "selector")));
                lookup = gestures.get("resolve", new org.blackhuhu.commandsystem.util.data_object.DataObject(
                        Map.of("keys", "MouseLeft"))).toCompletableFuture();
            }
            case 18 -> {
                if (!"input".equals(root.getFileNode().getAttributes().get("id")) || !lookup.isDone()) return false;
                check("onclick".equals(lookup.join().get("gesture").orElseThrow().toJava(String.class)), "初始绑定错误");
                click(5, 5);
            }
            case 19 -> {
                if (!verifyHits(root, 1)) return false;
                // 旧点击的按下与松开属于不同节点，不能改投新节点或仍悬停的旧节点。
                screen.mouseClicked(5, 5, 0);
                screen.mouseReleased(5, 25, 0);
                click(250, 120);
                screen.mouseClicked(5, 5, 0);
                Files.writeString(DIR.resolve("operation.json"), "{\"Ctrl+K\":\"onclick\"}");
            }
            case 20 -> {
                if (!gestures.getBridges().get("resolve").getDirtyMark().getAsBoolean()) return false;
                check(verifyHits(root, 1), "未消费的点击或旧目标收到了事件");
                screen.mouseReleased(5, 5, 0);
                click(5, 5);
                screen.mouseMoved(5, 5);
                screen.keyPressed(GLFW.GLFW_KEY_K, 0, GLFW.GLFW_MOD_CONTROL);
                screen.keyReleased(GLFW.GLFW_KEY_K, 0, GLFW.GLFW_MOD_CONTROL);
            }
            case 21 -> {
                if (!verifyHits(root, 2)) return false;
                screen.mouseMoved(5, 25);
                screen.keyPressed(GLFW.GLFW_KEY_K, 0, GLFW.GLFW_MOD_CONTROL);
                screen.keyReleased(GLFW.GLFW_KEY_K, 0, GLFW.GLFW_MOD_CONTROL);
            }
            case 22 -> {
                if (!verifyHits(root, -100)) return false;
                check(screen.keyPressed(GLFW.GLFW_KEY_ESCAPE, 0, 0) && !page.isClosed(), "结束前未保留页面");
                log("HTML input: consumed leaf stopped propagation, empty hit ignored, unhandled child bubbled, live Ctrl+K remap passed");
                return true;
            }
            default -> throw new AssertionError("未知步骤 " + step);
        }
        lastChange = frames;
        step++;
        return false;
    }

    boolean released() { return page.isClosed(); }

    private void click(int x, int y) {
        screen.mouseClicked(x, y, 0);
        screen.mouseReleased(x, y, 0);
    }

    private boolean verifyHits(VirtualNode root, int expected) {
        var value = root.children().getFirst().get("text", String.class).orElseThrow();
        if (Integer.toString(expected).equals(value)) return true;
        check(expected == 1 && value.equals("0") || expected == 2 && value.equals("1")
                || expected == -100 && value.equals("2"), "操作次数或消费顺序有误 " + value);
        return false;
    }

    private static DataObject rows(String... keys) {
        var entries = Arrays.stream(keys).map(k -> Map.of("key", k, "name", k.toUpperCase(java.util.Locale.ROOT))).toList();
        return BuiltinCodecs.fromMap(DataObjectTypeRegister.shared(), Map.of("entries", entries));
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
