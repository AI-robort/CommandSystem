package org.blackhuhu.commandsystem.gui_vm;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gui.GuiGraphics;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.gui_vm.OperationFrame;
import org.blackhuhu.commandsystem.api.subsystem.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterComponent;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterCss;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterLayout;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterScope;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderArea;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderFunction;
import org.blackhuhu.commandsystem.api.subsystem.html.render.VirtualNode;
import org.blackhuhu.commandsystem.api.subsystem.html.scope.HtmlScope;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.GuiRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.CssProperty;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlComponent;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlRef;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.LayoutMethod;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.ScopeMethod;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.subsystem.html.HtmlRegistryImpl;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;

import static org.blackhuhu.commandsystem.gui_vm.GuiProbe.check;
import static org.blackhuhu.commandsystem.gui_vm.GuiProbe.expect;

/** 只用正式工厂、签发的玩家句柄和只读视图观察页面。文件写入模拟在外部编辑。 */
final class HtmlPageScenario {
    private static final Path DIR = Path.of("config/command_system/html-check");
    private static final String PATH = "html-check/main.html";
    private static final String CARD = "<template><probe label='{{name}}'/><slot/></template>";
    private static final AtomicInteger created = new AtomicInteger(), closed = new AtomicInteger();
    private static final AtomicInteger measured = new AtomicInteger(), layouts = new AtomicInteger();
    private static final AtomicInteger computed = new AtomicInteger(), expanded = new AtomicInteger();
    private static final CompletableFuture<List<ScopeMethod.Row>> gate = new CompletableFuture<>();
    private static final CompletableFuture<List<ScopeMethod.Row>> closeGate = new CompletableFuture<>();
    private static volatile boolean waiting, closing;
    private static int draws;
    private static HtmlComponent.OperationNode retained;

    private static DataObject object(Map<String, ?> values) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(values);
    }

    @RegisterComponent("probe") @Version("1")
    static final class Probe implements HtmlComponent {
        @Override public Instance create(FileNode node, Bindings bindings) {
            created.incrementAndGet();
            bindings.style("tone", "1");
            return new Item();
        }
    }

    private static final class Item implements HtmlComponent.Instance, AutoCloseable {
        boolean released;
        @Override public List<RenderFunction> render() {
            return List.of(new RenderFunction() {
                @Override public int minHeight(DataObject data, int width) {
                    check(!RenderSystem.isOnRenderThread() && !released, "测量阻塞渲染线程或实例已释放");
                    measured.incrementAndGet();
                    return 10 * Math.max(1, Math.ceilDiv(label(data).length() * 10, Math.max(width, 1)));
                }

                @Override public void render(RenderFrame frame, DataObject data, RenderArea area) {
                    check(!released && RenderSystem.isOnRenderThread() && data instanceof VirtualNode, "绘制目标错误");
                    check(frame.getGuiGraphics().containsPointInScissor(area.x(), area.y()), "绘制裁剪范围错误");
                    check(!label(data).equals("stale"), "过期的候选被绘制");
                    frame.getGuiGraphics().fill(area.x(), area.y(), area.x() + 1, area.y() + 1, 0xffeeeeee);
                    draws++;
                }
            });
        }

        @Override public boolean operate(OperationFrame frame, HtmlComponent.OperationNode node) {
            if (!frame.getKey().equals("probe.press")) return false;
            node.put("count", node.get("count", Integer.class).orElse(0) + 1);
            retained = node;
            return true;
        }

        @Override public void close() {
            check(!released, "组件重复释放");
            released = true;
            closed.incrementAndGet();
        }
    }

    @RegisterCss(value = "tone", inherited = true) @Version("1")
    static final class Tone implements CssProperty<Integer> {
        @Override public Integer compute(String value) {
            computed.incrementAndGet();
            return Integer.valueOf(value);
        }
        @Override public List<RenderFunction> render(Integer value) {
            return List.of(new RenderFunction() {
                @Override public int minHeight(DataObject data, int width) { return 0; }
                @Override public void render(RenderFrame frame, DataObject data, RenderArea area) {
                    check(value.equals(data.get("tone").orElseThrow().toJava(Integer.class)), "样式与快照不一致");
                }
            });
        }
    }

    @RegisterCss(value = "span", layouts = "size") @Version("1")
    static final class Span implements CssProperty<Integer> {
        @Override public Integer compute(String value) { return Integer.valueOf(value); }
        @Override public List<RenderFunction> render(Integer value) { return List.of(); }
    }

    @RegisterLayout(value = "size", dependsOn = "span") @Version("1")
    static final class Size implements LayoutMethod {
        @Override public void layout(Box box) {
            layouts.incrementAndGet();
            var area = box.getArea();
            box.setArea(new RenderArea(2, area.y(), Math.min(box.getAvailableArea().w() - 2,
                    box.get("span", Integer.class).orElseThrow()), 0));
        }
    }

    @RegisterScope("rows") @Version("1")
    static final class Rows implements ScopeMethod {
        @Override public Binding create(FileNode node, String expression) {
            return new Binding() {
                @Override public CompletionStage<List<Row>> expand(HtmlScope scope) {
                    expanded.incrementAndGet();
                    return scope.get(expression).thenCompose(v -> {
                        String text = v.orElseThrow().toJava(String.class);
                        if (text.equals("hold")) {
                            waiting = true;
                            return gate;
                        }
                        if (text.equals("closing")) {
                            closing = true;
                            return closeGate;
                        }
                        return CompletableFuture.completedStage(Arrays.stream(text.split(","))
                                .map(key -> new Row(key, object(Map.of("row", key)))).toList());
                    });
                }
                @Override public void close() {}
            };
        }
    }

    private static String label(DataObject data) { return data.get("label").orElseThrow().toJava(String.class); }
    private static int tone(VirtualNode item) { return item.get("tone", Integer.class).orElseThrow(); }
    private static DataObject fields(String title, String rows) {
        return object(Map.of("payload", object(Map.of("title", title)), "keys", rows));
    }

    private static void mutateSubmitted(DataObject input) {
        input.get("payload").orElseThrow().toJava(DataObject.class).put("title", "changed after submission");
    }

    private static void style(String color) throws IOException {
        Files.writeString(DIR.resolve("main.css"), ".group > #header { tone: " + color
                + "; span: 50 } .group:hover > #header {tone: 9}");
    }

    private final GuiVM gui;
    private final HtmlRef page;
    private final UUID guiKey;
    private final DataHandle direct, foreign;
    private final CompletableFuture<List<DataObject>> replies;
    private CompletableFuture<DataObject> pending;
    private HtmlRef independent;
    private UUID independentId;
    private HtmlRef.View first;
    private VirtualNode header;
    private int step, idle, cleanCount, beforeLayout, beforeMeasure, beforeExpand;
    private int frames;
    private boolean clickedDuringFailure;
    private int beforeCycle = -1;
    private HtmlRef.View beforeCycleView;

    HtmlPageScenario(GuiRegistry registry) throws IOException {
        Files.createDirectories(DIR);
        Files.writeString(DIR.resolve("main.html"), """
                <import path="main.css"/>
                <import path="card.html" as="card"/>
                <template>
                   <div class="group">
                      <probe id="header" label="{{payload.title}}"/>
                      <probe rows="keys" label="{{row}}" span="20"/>
                      <card name="imported"><probe label="projection"/></card>
                   </div>
                </template>
                """);
        Files.writeString(DIR.resolve("card.html"), CARD);
        style("3");
        var data = fields("short", "a,b");
        var options = object(Map.of("path", PATH, "data", data));
        gui = registry.create(List.of(HtmlRegistry.KEY), object(Map.of("html", options)));
        guiKey = gui.getKey();
        page = HtmlRegistryImpl.getInstance().getRef(gui).orElseThrow();
        direct = ClientManager.getInstance().call("html_instance", options);
        foreign = ClientManager.getInstance().call("html_instance", options);
        mutateSubmitted(data);
        check(direct.getBridges().keySet().equals(java.util.Set.of("read", "destroy")), "HTML 句柄未授权");
        check(ClientManager.getInstance().call("html_instance", object(Map.of("id", guiKey, "path", PATH)))
                .getBridges().isEmpty(), "外部申请可伪造页面 ID");
        var one = direct.get("read", null);
        var two = direct.get("read", null);
        replies = one.thenCombine(two, List::of).toCompletableFuture();
    }

    boolean done() { return step == 19; }
    String status() {
        return "html_instance: step " + step + ", frames " + frames + ", draws " + draws +
                ", created " + created + ", released " + closed + ", lastError " + page.getLastError();
    }

    private record Input(String getKey, DataObject getData) implements OperationFrame {}
    private record Frame(GuiGraphics getGuiGraphics, int getMouseX, int getMouseY, int getScreenWidth,
                         int getScreenHeight, float getPartialTick) implements RenderFrame {}

    private static CompletableFuture<DataObject> destroy(DataHandle handle, UUID id) {
        return handle.get("destroy", object(Map.of("id", id))).toCompletableFuture();
    }

    private static HtmlRef ref(DataObject result) {
        check(result.get("errorCode").isEmpty(), "申请页面失败 " + result.values());
        return result.get("ref").orElseThrow().toJava(HtmlRef.class);
    }

    void draw(RenderFrame original) throws Exception {
        frames++;
        var frame = new Frame(original.getGuiGraphics(), 3, step == 3 ? 2 : -1,
                step == 13 ? 32 : original.getScreenWidth(), original.getScreenHeight(), original.getPartialTick());
        gui.render(frame);
        if (independent != null && !independent.isClosed()) independent.render(frame);
        if (step < 8 && page.getLastError().isPresent()) throw new AssertionError(status(), page.getLastError().get());
        if (pending != null && !pending.isDone()) return;
        check(guiKey.equals(gui.getKey()), "界面 ID 变化");
        var view = page.getView().orElse(null);
        var node = view == null ? null : view.getRoots().getFirst().children().getFirst();
        switch (step) {
            case 0 -> {
                if (!replies.isDone() || node == null) return;
                var a = replies.join().getFirst();
                var b = replies.join().getLast();
                independent = ref(a);
                independentId = a.get("id").orElseThrow().toJava(UUID.class);
                var two = ref(b);
                var id = b.get("id").orElseThrow().toJava(UUID.class);
                check(two != independent && two != page && !id.equals(independentId) && !guiKey.equals(id), "同路径串页");
                two.close();
                pending = destroy(direct, id);
                first = view;
                header = node;
                var items = view.getRoots().getFirst().children();
                check(items.size() == 4 && node.getArea().w() == 50 && node.getArea().h() == 10
                        && tone(node) == 3 && label(node).equals("short"), "首版样式或尺寸错误");
                var imported = items.getLast().children();
                check(label(imported.getFirst()).equals("imported")
                        && label(imported.getLast().children().getFirst()).equals("projection"), "嵌套导入或插槽错误");
                check(view.hitTest(2, 0).orElseThrow() == node && view.hitTest(52, 0).orElseThrow() != node, "命中边界错误");
                expect(UnsupportedOperationException.class, () -> node.put("count", 9));
            }
            case 1 -> {
                check(!pending.join().get("destroyed").orElseThrow().toJava(Boolean.class), "close 未解除数据库绑定");
                pending = destroy(foreign, independentId);
            }
            case 2 -> {
                if (independent.getView().isEmpty()) return;
                check(pending.join().get("errorCode").orElseThrow().toJava(String.class).equals("FORBIDDEN")
                        && !independent.isClosed(), "另一句柄销毁了页面");
                if (idle++ == 0) {
                    beforeMeasure = measured.get();
                    beforeLayout = layouts.get();
                    cleanCount = computed.get();
                    beforeExpand = expanded.get();
                }
                if (idle <= 4) return;
                check(first == view && beforeMeasure == measured.get() && beforeLayout == layouts.get()
                        && cleanCount == computed.get(), "干净帧重复编译或排布");
            }
            case 3 -> {
                if (tone(node) != 9) return;
                check(beforeLayout == layouts.get() && header.getInstanceId() == node.getInstanceId(),
                        "仅 hover 颜色变化触发了排布或替换身份");
            }
            case 4 -> {
                if (tone(node) != 3 || !independent.getView().orElseThrow().getRoots().getFirst()
                        .children().getFirst().getStates().isEmpty()) return;
                for (int i = 0; i < 2; i++) gui.operate(new Input("probe.press", object(Map.of("x", 2, "y", 1))));
                expect(IllegalStateException.class, () -> retained.put("count", 3));
            }
            case 5 -> {
                if (node.get("count", Integer.class).orElse(0) != 2) return;
                check(header.get("count").isEmpty() && independent.getView().orElseThrow().hitTest(2, 1)
                        .orElseThrow().get("count").isEmpty(), "操作改写旧版或另一个界面");
                check(expanded.get() == beforeExpand, "交互更新重新展开了无关作用域");
                page.submit(fields("stale", "hold"));
            }
            case 6 -> {
                if (!waiting) return;
                check(label(node).equals("short"), "等待时丢失当前画面");
                var input = fields("one-two-three", "b,a");
                page.submit(input);
                mutateSubmitted(input);
            }
            case 7 -> {
                if (!label(node).equals("one-two-three")) return;
                check(gate.complete(List.of()), "外部作用域任务被页面取消");
                var rows = view.getRoots().getFirst().children();
                check(node.getArea().h() == 30 && rows.get(1).getArea().y() == 30, "文本高度没有向父节点传递");
                check(label(rows.get(1)).equals("b") && rows.get(1).getInstanceId() ==
                        first.getRoots().getFirst().children().get(2).getInstanceId(), "循环重排丢失稳定键");
                check(label(header).equals("short") && header.getArea().h() == 10 && tone(header) == 3,
                        "重新发布改写了旧视图");
                check(node.get("count", Integer.class).orElse(0) == 2, "节点私有数据被整页提交覆盖");
                style("invalid");
            }
            case 8 -> {
                if (!direct.getBridges().get("read").getDirtyMark().getAsBoolean()) return;
                pending = destroy(direct, independentId);
            }
            case 9 -> {
                check(pending.join().get("destroyed").orElseThrow().toJava(Boolean.class)
                        && independent.isClosed(), "原句柄销毁失败");
                if (page.getLastError().isEmpty()) return;
                check(tone(node) == 3 && view.hitTest(2, 1).orElseThrow() == node, "编译失败替换了旧画面");
                if (!clickedDuringFailure) {
                    clickedDuringFailure = true;
                    gui.operate(new Input("probe.press", object(Map.of("x", 2, "y", 1))));
                    return;
                }
                if (node.get("count", Integer.class).orElse(0) != 3) return;
                style("6");
            }
            case 10 -> {
                if (beforeCycle < 0) {
                    if (page.getLastError().isPresent() || tone(node) != 6) return;
                    beforeCycle = closed.get();
                    beforeCycleView = view;
                    Files.writeString(DIR.resolve("card.html"), """
                            <import path="main.html" as="cycle"/>
                            <template><probe label="transient"/><cycle/></template>
                            """);
                    return;
                }
                if (beforeCycleView != null) {
                    if (page.getLastError().isEmpty()) return;
                    check(page.getLastError().get().getMessage().contains("循环") && beforeCycleView == view
                            && closed.get() == beforeCycle + 1, "循环导入未释放候选资源或改动了旧版");
                    Files.writeString(DIR.resolve("card.html"), CARD);
                    beforeCycleView = null;
                    return;
                }
                if (page.getLastError().isPresent()) return;
                check(node.getInstanceId() == header.getInstanceId() && tone(header) == 3
                        && header.getFileNode() != node.getFileNode(), "文件版本混合或丢失实例");
                check(node.get("count", Integer.class).orElseThrow() == 3, "修复文件后丢失回退期间的操作");
                page.submit(fields("one-two-three", "a,a"));
            }
            case 11 -> {
                if (page.getLastError().isEmpty()) return;
                check(label(node).equals("one-two-three"), "重复键发布了部分节点");
                page.submit(fields("one-two-three", "a"));
            }
            case 12 -> {
                if (page.getLastError().isPresent() || view.getRoots().getFirst().children().size() != 3) return;
                check(created.get() - closed.get() == 4, "移除节点未释放或兼容更新重建了实例");
                pending = destroy(foreign, guiKey);
            }
            case 13 -> {
                check(pending.join().get("errorCode").orElseThrow().toJava(String.class).equals("FORBIDDEN"),
                        "GuiVM 所有权未绑定到相同 ID");
                if (node.getArea().w() != 30) return;
                check(node.getArea().h() == 50 && view.hitTest(31, 49).orElseThrow() == node
                        && view.hitTest(32, 49).isEmpty(), "改宽后的高度、可见区域或命中未同步");
            }
            case 14 -> {
                if (node.getArea().w() != 50) return;
                page.submit(fields("pending-close", "closing"));
            }
            case 15 -> {
                if (!closing) return;
                ((AutoCloseable) gui).close();
                check(page.isClosed() && page.getView().isEmpty(), "关闭后仍有页面");
                pending = destroy(foreign, guiKey);
            }
            case 16 -> {
                check(!pending.join().get("destroyed").orElseThrow().toJava(Boolean.class), "界面关闭后数据库残留 ID");
                expect(IllegalStateException.class, () -> page.submit(fields("late", "x")));
            }
            case 17 -> {
                if (closed.get() != created.get()) return;
                closeGate.complete(List.of());
            }
            case 18 -> check(draws > 0 && closed.get() == created.get() && page.getView().isEmpty(),
                    "资源未完全释放或迟到的候选复活");
            default -> throw new AssertionError("步骤 " + step);
        }
        step++;
    }
}
