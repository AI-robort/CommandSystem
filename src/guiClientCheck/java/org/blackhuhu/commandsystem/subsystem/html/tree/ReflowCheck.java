package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterCss;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderArea;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderFunction;
import org.blackhuhu.commandsystem.api.subsystem.html.render.VirtualNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.CssProperty;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlRef;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ClientManager;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** 同一页面逐步改变几何，逐项和用相同输入新开的页面比较。两个实例均通过公开句柄申请。 */
final class ReflowCheck {
    private static final String PATH = "html-check/relative.html";
    private static final String CAPTION = "文字撑开父容器，后一个节点应当跟着往下移动。";
    private static final List<DataObject> CASES = List.of(
            input("auto", "flex", 3, 7, "short", "center"),
            input("auto", "flex", 3, 45, "short", "center"),
            input("62px", "flex", 3, 45, CAPTION, "center"),
            input("68%", "flex", 5, 8, CAPTION, "stretch"),
            input("68%", "none", 5, 8, CAPTION, "stretch"),
            input("75px", "none", 1, 20, "hidden update", "end"),
            input("75px", "flex", 1, 20, "visible", "end"),
            input("auto", "flex", 8, 0, CAPTION, "center"),
            input("auto", "flex", 0, 10, "short", "start"));

    @Version("1") @RegisterCss("test-height")
    public static final class Height implements CssProperty<Integer> {
        @Override public Integer compute(String value) { return Integer.valueOf(value); }
        @Override public List<RenderFunction> render(Integer value) {
            return List.of(new RenderFunction() {
                @Override public int minHeight(DataObject data, int width) { return value; }
                @Override public void render(RenderFrame frame, DataObject data, RenderArea area) {}
            });
        }
    }

    private static DataObject input(String width, String display, int padding, int height, String title, String align) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("width", width, "display", display,
                "pad", padding, "height", height, "caption", title, "align", align));
    }

    private static CompletableFuture<HtmlRef> open(DataObject input) {
        var opts = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("path", PATH, "data", input));
        return ClientManager.getInstance().call("html_instance", opts).get("read", null).thenApply(result ->
                result.get("ref").orElseThrow().toJava(HtmlRef.class)).toCompletableFuture();
    }

    private final CompletableFuture<HtmlRef> current;
    private CompletableFuture<HtmlRef> reference;
    private HtmlRef.View before;
    private int step;

    ReflowCheck() throws IOException {
        Files.writeString(Path.of("config/command_system").resolve(PATH), """
                <template>
                  <col width="222px" padding="3px">
                    <row gap="5px" align-items:="data.align">
                      <col width:="data.width" padding:="data.pad" display:="data.display">
                        <text text:="data.caption"/>
                        <div height="5px"/>
                      </col>
                      <col><text text="右侧也应当根据分配到的宽度重新换行"/><div height="4px"/></col>
                      <div width="8px" test-height:="data.height"/>
                    </row>
                    <text text="after"/>
                  </col>
                  <text text="second root"/>
                </template>
                """);
        current = open(CASES.getFirst());
        reference = open(CASES.getFirst());
    }

    String status() { return "reflow vs fresh views " + step + "/" + CASES.size(); }

    boolean draw(RenderFrame frame) {
        if (!current.isDone() || !reference.isDone()) return false;
        var active = current.join();
        var other = reference.join();
        active.render(frame);
        other.render(frame);
        for (var page : List.of(active, other)) {
            if (page.getLastError().isPresent()) throw new AssertionError(status(), page.getLastError().orElseThrow());
        }
        var view = active.getView().orElse(null);
        var expected = other.getView().orElse(null);
        if (view == null || view == before || expected == null) return false;
        if (before != null && ((PageView) view).byId != ((PageView) before).byId)
            throw new AssertionError("局部更新重建了索引 " + status());
        compare(view.getRoots(), expected.getRoots());
        other.close();
        before = view;
        if (++step == CASES.size()) {
            active.close();
            return true;
        }
        active.submit(CASES.get(step));
        reference = open(CASES.get(step));
        return false;
    }

    private void compare(List<VirtualNode> nodes, List<VirtualNode> expected) {
        if (nodes.size() != expected.size()) throw new AssertionError(status());
        for (int i = 0; i < nodes.size(); i++) {
            var a = nodes.get(i);
            var b = expected.get(i);
            if (!a.getArea().equals(b.getArea()) || !a.getScreenArea().equals(b.getScreenArea())
                    || !a.getVisibleArea().equals(b.getVisibleArea()))
                throw new AssertionError(status() + " " + a.getFileNode().getTag() + " id=" + a.getInstanceId()
                        + " actual=" + a.getScreenArea() + "/" + a.getVisibleArea()
                        + " expected=" + b.getScreenArea() + "/" + b.getVisibleArea());
            compare(a.children(), b.children());
        }
    }
}
