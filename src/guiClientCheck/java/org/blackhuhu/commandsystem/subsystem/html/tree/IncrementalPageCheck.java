package org.blackhuhu.commandsystem.subsystem.html.tree;

import net.minecraft.client.gui.GuiGraphics;
import org.blackhuhu.commandsystem.api.subsystem.html.render.VirtualNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlRef;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.util.data_object.DataObject;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** 业务只经 html_instance 和绑定事件驱动。检查发布视图的实际编译、排布次数和旧快照。 */
public final class IncrementalPageCheck {
    private static final Path FILE = Path.of("config/command_system/html-check/incremental.html");
    private static final Path STYLE = FILE.resolveSibling("incremental.css");
    private static final String TEMPLATE = """
            <import path="incremental.css"/>
            <lua>
              caption = 'A'
              paper = '#1b2233'
              theme = '#ffaa11'
              function pigment() return ink or '#112233' end
            </lua>
            <template>
              <col id="outer">
                <col id="pane" height="100px">
                  <col id="flow">
                    <text id="leaf" white-space="pre-wrap" color:="pigment()" background-color:="paper" text:="caption"
                          paint:="ink = data.value" change:="caption = data.value" pair:="ink, paper = '#aa2200', '#992222'"/>
                    <text text="next" color:="data.tint"/>
                  </col>
                  <text id="tail" text="{{tail}}"/>
                </col>
                <col id="theme" color:="theme" switchTheme:="theme = data.value">
                  <text text="inherits"/>
                  <col color="#dd11dd"><text text="override"/></col>
                  <col color:="custom" override:="custom = data.value" clear:="custom = nil"><text text="conditional"/></col>
                </col>
                <div id="shelf" height="8px"><div rows="items" height="1px" label="{{row}}"/>%s</div>
              </col>
            </template>
            """.formatted("<div height='1px'/>".repeat(986));

    private record Frame(GuiGraphics getGuiGraphics, int getScreenWidth, int getScreenHeight) implements RenderFrame {
        @Override public int getMouseX() { return -1; }
        @Override public int getMouseY() { return -1; }
        @Override public float getPartialTick() { return 0; }
    }

    private final CompletableFuture<HtmlRef> request;
    private final StringBuilder summary = new StringBuilder("Incremental 1000 nodes");
    private HtmlRef page;
    private CompletableFuture<List<ValueContainer>> event;
    private PageView before;
    private ReflowCheck reflow;
    private int step, idle;

    public IncrementalPageCheck() throws IOException {
        Files.createDirectories(FILE.getParent());
        Files.writeString(STYLE, "#tail { color: #bbbbbb }");
        Files.writeString(FILE, TEMPLATE);
        var handle = ClientManager.getInstance().call("html_instance", new DataObject(Map.of(
                "path", "html-check/incremental.html", "data", input("#ffffff", "after", 0))));
        request = handle.get("read", null).thenApply(reply -> reply.get("ref").orElseThrow().toJava(HtmlRef.class))
                .toCompletableFuture();
    }

    private static DataObject input(String color, String tail, int extra) {
        return new DataObject(Map.of("tint", color, "tail", tail, "unused", extra, "items", "a"));
    }

    public boolean done() { return step == 19; }

    public String status() { return summary + ", step " + step + (reflow == null ? "" : "\n" + reflow.status()); }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static int color(VirtualNode node) { return node.get("color", Integer.class).orElseThrow(); }

    private static VirtualNode leaf(PageView view) {
        return view.getRoots().getFirst().children().getFirst().children().getFirst().children().getFirst();
    }

    private void submit(PageView view, VirtualNode node, String key, String value) {
        before = view;
        event = node.getOperations().get(key).call(new DataObject(Map.of("value", value))).toCompletableFuture();
    }

    private void work(PageView view, int compiled, int arranged) {
        check(view.byId == before.byId, "局部更新替换了整页索引");
        check(view.compiledNodes == compiled && view.arrangedNodes == arranged,
                status() + " 实际编译 " + view.compiledNodes + "，排布 " + view.arrangedNodes);
        check(before.item(999) == view.item(999), "触碰了无关子树");
    }

    public void draw(RenderFrame frame) throws IOException {
        if (reflow != null) {
            if (reflow.draw(new Frame(frame.getGuiGraphics(), frame.getScreenWidth(), frame.getScreenHeight()))) step++;
            return;
        }
        if (!request.isDone()) return;
        if (page == null) page = request.join();
        if (step == 2 && idle < 6) {
            // 游戏仍在绘制其他层。本页暂不接收渲染帧，连续两笔已完成的写入只应留下一个待更新属性。
            if (!event.isDone()) return;
            event.join();
            check(page.getView().orElseThrow() == before && color(leaf(before)) == 0xff112233,
                    "脏回调自行发布了画面");
            if (idle++ == 0) submit(before, leaf(before), "paint", "#ffffff");
            return;
        }
        page.render(new Frame(frame.getGuiGraphics(), frame.getScreenWidth(), frame.getScreenHeight()));
        if (event != null && !event.isDone()) return;
        if (event != null) event.join();
        if (step != 10 && step != 11 && page.getLastError().isPresent())
            throw new AssertionError(status(), page.getLastError().orElseThrow());
        if (page.getView().isEmpty()) return;
        var view = (PageView) page.getView().orElseThrow();
        var root = view.getRoots().getFirst();
        var first = leaf(view);
        var flow = first.getParent().orElseThrow();
        var following = flow.children().get(1);
        var tail = root.children().getFirst().children().get(1);
        var theme = root.children().get(1);
        var inherited = theme.children().getFirst();
        var fixed = theme.children().get(1);
        var dynamic = theme.children().getLast();
        var last = dynamic.children().getFirst();
        switch (step) {
            case 0 -> {
                check(view.byId.size() == 1000 && view.compiledNodes == 1000 && color(first) == 0xff112233, "首版数量或颜色错误");
                submit(view, first, "paint", "#112233");
            }
            case 1 -> {
                if (++idle < 8) return;
                check(before == view, "求值结果相同时发布了新画面");
                idle = 0;
                submit(view, first, "paint", "#eeeeee");
            }
            case 2 -> {
                check(color(first) != 0xffeeeeee, "同一属性在恢复之前的中间值被发布");
                if (color(first) != 0xffffffff) return;
                work(view, 1, 0);
                check(color(leaf(before)) == 0xff112233 && first != leaf(before)
                        && following.getParent().orElseThrow() == flow && flow.children().getFirst() == first
                        && first == view.hitTest(0, 1).orElseThrow(), "父、子或命中索引混入另一版快照");
                summary.append(", two writes while paused -> latest color 1 compile / 0 layouts");
                submit(view, first, "pair", "");
            }
            case 3 -> {
                if (color(first) != 0xffaa2200 || first.get("background-color", Integer.class).orElseThrow() != 0xff992222) return;
                work(view, 1, 0);
                submit(view, first, "change", "B");
            }
            case 4 -> {
                if (!first.get("text", String.class).orElseThrow().equals("B")) return;
                work(view, 1, 1);
                check(view.geometry == before.geometry && view.item(4) == before.item(4), "同高文字移动了其他节点");
                submit(view, first, "change", "B\nC");
            }
            case 5 -> {
                if (first.getArea().h() != 18) return;
                work(view, 1, 3);
                check(following.getScreenArea().y() == 18 && tail.getScreenArea().y() == 27
                        && view.hitTest(0, 12).orElseThrow() == first
                        && before.hitTest(0, 12).orElseThrow() != leaf(before) && view.item(6) == before.item(6),
                        "高度、兄弟位置、裁剪与命中没有按边界同步");
                summary.append(", same-height 1/1, grew 1/3 up to fixed parent");
                submit(view, theme, "switchTheme", "#aaaaaa");
            }
            case 6 -> {
                if (color(last) != 0xffaaaaaa) return;
                work(view, 4, 0);
                check(color(inherited) == color(theme) && color(fixed.children().getFirst()) == 0xffdd11dd
                        && view.item(8) == before.item(8) && view.item(9) == before.item(9), "继承穿过了覆盖值");
                submit(view, dynamic, "override", "#aaaaaa");
            }
            case 7 -> {
                if (view == before) return;
                work(view, 1, 0);
                submit(view, theme, "switchTheme", "#00ff00");
            }
            case 8 -> {
                if (color(inherited) != 0xff00ff00) return;
                work(view, 2, 0);
                check(color(last) == 0xffaaaaaa, "相同值的显式覆盖被错误合并");
                submit(view, dynamic, "clear", "");
            }
            case 9 -> {
                if (color(last) != 0xff00ff00) return;
                work(view, 2, 0);
                summary.append(", inherited 4/0, masked 2/0, unmasked 2/0");
                submit(view, first, "paint", "invalid");
            }
            case 10 -> {
                if (page.getLastError().isEmpty()) return;
                check(view == before && color(first) == 0xffaa2200, "失败的局部更新污染了旧画面");
                submit(view, first, "paint", "#eeaa66");
            }
            case 11 -> {
                if (color(first) != 0xffeeaa66) return;
                work(view, 1, 0);
                check(page.getLastError().isEmpty(), "修复后未清除错误");
                summary.append(", batched keys, snapshot isolation and recovery passed");
                before = view;
                idle = 0;
                page.submit(input("#ffffff", "after", 42));
            }
            case 12 -> {
                if (++idle < 8) return;
                check(view == before, "未使用的外部字段发布了新画面");
                page.submit(input("#aabbcc", "after", 42));
            }
            case 13 -> {
                if (color(following) != 0xffaabbcc) return;
                work(view, 1, 0);
                before = view;
                page.submit(input("#aabbcc", "tail", 42));
            }
            case 14 -> {
                if (!tail.get("text", String.class).orElseThrow().equals("tail")) return;
                work(view, 1, 1);
                summary.append(", unused input skipped, data.tint 1/0, interpolation 1/1");
                before = view;
                var expanded = input("#aabbcc", "tail", 42);
                expanded.put("items", "b,a");
                page.submit(expanded);
            }
            case 15 -> {
                if (view.byId.size() != 1001) return;
                check(view.compiledNodes == 1 && view.arrangedNodes == 3 && view.item(14).compiled().id()
                        == before.item(13).compiled().id(), "作用域插入重复编译或排布 " + view.compiledNodes + "/" + view.arrangedNodes);
                check(view.item(3).compiled().data() == before.item(3).compiled().data(), "新增一行使其他分支丢失编译缓存");
                before = view;
                Files.writeString(STYLE, "#tail { color: #aa4422 }");
            }
            case 16 -> {
                if (color(tail) != 0xffaa4422) return;
                check(view.compiledNodes == 1 && view.arrangedNodes == 0
                        && view.item(3).compiled().data() == before.item(3).compiled().data(), "单条 CSS 热更新重编译了无关分支");
                check(color(leaf(before)) == color(first) && leaf(before).getFileNode() != first.getFileNode(),
                        "模板版本交接错误");
                summary.append(", inserted row 1/3, CSS reload 1/0");
                submit(view, first, "paint", "#445566");
            }
            case 17 -> {
                if (color(first) != 0xff445566) return;
                work(view, 1, 0);
                page.close();
                reflow = new ReflowCheck();
            }
            default -> throw new AssertionError(status());
        }
        step++;
    }
}
