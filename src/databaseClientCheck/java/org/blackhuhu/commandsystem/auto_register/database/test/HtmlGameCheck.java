package org.blackhuhu.commandsystem.auto_register.database.test;

import net.minecraft.client.gui.GuiGraphics;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputFrame;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputRouter;
import org.blackhuhu.commandsystem.api.gui_vm.*;
import org.blackhuhu.commandsystem.api.sub_system.html.*;
import org.blackhuhu.commandsystem.api.sub_system.html.css.CssProperty;
import org.blackhuhu.commandsystem.api.sub_system.html.file.scope.*;
import org.blackhuhu.commandsystem.api.sub_system.html.register.*;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.*;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.NodeWatch;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.*;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.update.ReloadLevel;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.auto_register.html.HtmlComponents;
import org.blackhuhu.commandsystem.auto_register.html.ScopeMethods;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree.UpdateCounts;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** 由真实 FML 扫描提供第三方声明。只改隔离世界里的页面文件，不主动触发刷新。 */
public final class HtmlGameCheck implements AutoCloseable {
    private static final Path DIR = DatabasePaths.root().resolve("html_probe");
    private static final AtomicInteger draws = new AtomicInteger(), watches = new AtomicInteger();
    static RenderContext captured;
    private static final java.util.concurrent.atomic.AtomicReference<Runnable> duringUpdate =
            new java.util.concurrent.atomic.AtomicReference<>();
    private static final String PAGE = """
            <import path="theme.css"/>
            <import path="amount.lua" as="helper"/>
            <import path="card.html" as="card"/>
            <lua>
              count = 0
              function increase() count = count + 1 end
              function change() return command.exec([[html data {"visible":false,"label":"changed"}]]) end
            </lua>
            <template>
              <probe id="action" text="N{{count}}" onclick="count = count + helper.add()"/>
              <text id="label" text="{{label}}"/>
              <div scope="host" probe-if="visible" style="height: 16px; text-align: center; color: #98eabb; font-size: 10px; white-space: pre">
                <div><text text="inside {{count}}"/></div>
              </div>
              <card style="height: 16px"/>
              <div id="rows" scope="rows" for="item in rows" track-by="key" style="height: 24px; row-height: 12px">
                <text text="{{item.label}}"/><text text="{{count}}" style="text-align: left"/>
              </div>
              <div id="unrelated" style="display: none"><!-- cold --></div>
            </template>
            """.replace("<!-- cold -->", "<div class='unrelated'/>".repeat(512));
    @Version("1.0.0") @RegisterComponent(name = "probe", since = "1")
    public static final class Probe extends HtmlComponents.Container {
        @Override public void tick(RenderNode node, float partialTick) {
            var action = duringUpdate.getAndSet(null);
            if (action != null) action.run();
        }
    }

    @Version("1.0.0") @RegisterScope(name = "probe-if", since = "1")
    public static final class If implements ScopeMethod {
        @Override public NodeWatch create(String key, String expression, RenderRoot root, CompiledTree.Node node) {
            watches.incrementAndGet();
            return new ScopeMethods.Conditional().create(key, expression, root, node);
        }
    }

    @Version("1.0.0") @RegisterRenderPass(value = "probe-paint", order = -7, since = "1")
    public static final class Paint implements CssProperty {
        @Override public RenderPass renderFactory(String value) {
            if (!value.equals("on")) throw new AssertionError("自定义 CSS 值不匹配");
            return new RenderPass("probe-paint", -7, new CustomRender() {
                public int minHeight(int width) { return 0; }
                public int minWidth(int height) { return 0; }
                public void render(GuiGraphics graphics, int x, int y, float tick, RenderArea area) {
                    draws.incrementAndGet();
                    graphics.fill(area.x(), area.y(), area.x() + 2, area.y() + 2, 0xffffffff);
                }
            });
        }
    }

    @Version("1.0.0") @RegisterRenderLayer(key = "html-check", order = 0)
    public static final class Monitor implements RenderLayer.Factory {
        public RenderLayer create(RenderContext context, DataObject data) {
            captured = context;
            return new RenderLayer() {
                public void render(GuiGraphics graphics, int x, int y, float tick) {}
                public boolean isActive() { return false; }
                public void setActive(boolean active) {}
                public boolean isMouseOver(double x, double y) { return false; }
                public boolean onInput(GuiInputFrame frame, GuiInputRouter router) { return false; }
                public void close() {}
            };
        }
    }

    private final Consumer<String> log;
    private final HtmlRegistry registry;
    private final GuiVM vm;
    private final DataObject arguments, initial;
    private GuiVM second;
    private HtmlPage other;
    private org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaFrame command;
    private org.blackhuhu.commandsystem.api.sub_system.html.tree.page.HtmlLua cssBinding;
    private int beforeCss;
    private final HtmlPage page;
    private final RenderContext context;
    private RenderTreeBuffer.View held;
    private RenderNode.Identity action;
    private RenderRoot.Identity scope;
    private org.blackhuhu.commandsystem.api.sub_system.html.tree.render.RenderMethod text;
    private int step, waited;
    private long generation;
    private Throwable renderError;
    private boolean closed;

    HtmlGameCheck(DataObject empty, Consumer<String> log) throws IOException {
        this.log = log;
        Files.createDirectories(DIR);
        write("main.html", PAGE);
        theme("#ff0000");
        write("amount.lua", "function add() return 2 end");
        write("card.html", "<template><text text='child'/></template>");
        var gui = DatabaseNetwork.ClientEvents.gui();
        registry = gui.get(HtmlRegistry.KEY, HtmlRegistry.class).orElseThrow();
        check(registry.isScope("slot") && registry.scopeMethod("for") != null && registry.layout("width") != null
                && registry.event("onclick") != null && registry.errorHandler("html") != null
                && registry.renderPass("probe-paint") != null && registry.component("probe") != null
                && registry.pageLua("html") != registry.pageLua("html"), "下属注册不完整");
        log.accept("HTML_REGISTRY domains=8 addon=true");
        initial = empty.with("visible", true).with("label", "stable");
        arguments = empty.with("html", empty.with("path", "htmlProbe:main.html").with("data", initial));
        vm = gui.create(List.of("html", "html-check"), arguments);
        context = captured;
        page = registry.page(context).orElseThrow();
    }

    void render(GuiGraphics graphics) {
        try {
            vm.render(graphics, 2, 2, 0);
            if (second != null) second.render(graphics, 2, 2, 0);
        }
        catch (Throwable error) { renderError = error; }
    }
    private void write(String name, String value) throws IOException {
        Files.writeString(DIR.resolve(name), value);
        log.accept("HTML_DISK " + name);
        waited = 0;
    }
    private void theme(String color) throws IOException {
        write("theme.css", "#action { color: " + color + "; height: 18px; probe-paint: on; }");
    }
    private static void check(boolean condition, String text) { if (!condition) throw new AssertionError(text); }
    boolean tick() throws IOException {
        if (renderError != null) throw new AssertionError(renderError);
        if (++waited > 320) throw new AssertionError("HTML timeout step=" + step + " progress=" + page.progress()
                + " draws=" + draws + " watches=" + watches, page.lastError().orElse(null));
        try (var view = page.acquire()) {
            if (step < 5 && view.lastError().isPresent()) throw new AssertionError("HTML step=" + step, view.lastError().get());
            var root = view.current().orElse(null);
            if (root == null) return false;
            var node = root.nodes().getFirst();
            var label = root.nodes().get(1);
            int x = root.childBoxes().window().x() + root.childBoxes().canvas().x() + node.frame().x() + 2;
            int y = root.childBoxes().window().y() + root.childBoxes().canvas().y() + node.frame().y() + 2;
            if (step > 0) check(scope == root.identity() && action == node.identity()
                    && label.slots().getFirst().method() == text, "换版丢失身份或绘制方法");
            if (held != null) {
                var old = held.current().orElseThrow();
                check(old.lua().sharesRefWith(root.lua()), "换版丢失 Ref");
                if (step == 1) {
                    check("N0".equals(old.nodes().getFirst().values().get("text")), "旧视图被改写");
                    if (old.generation() != root.generation()) {
                        held.close();
                        held = null;
                    }
                }
            }
            switch (step) {
                case 0 -> {
                    if (draws.get() == 0) return false;
                    check(watches.get() > 0 && root.rootList().size() == 2, "分域未生效");
                    var inside = root.rootList().getFirst().nodes().getFirst().childNodes().getFirst();
                    var style = inside.slots().getFirst().source();
                    check("center".equals(style.property("text-align")) && "#98eabb".equals(style.property("color"))
                            && "10px".equals(style.property("font-size")) && "pre".equals(style.property("white-space")),
                            "首次发布未继承宿主样式 " + inside.values());
                    log.accept("HTML_INHERIT first=true scope=true align=center color=true fontSize=true whiteSpace=true");
                    check(node.values().get("color").equals("#ff0000") && node.slots().getLast().method()
                            == label.slots().getFirst().method(), "CSS 或共享绘制方法错误");
                    held = page.acquire();
                    action = node.identity();
                    scope = root.identity();
                    text = label.slots().getFirst().method();
                    check(vm.isMouseOver(x, y), "实际画布坐标未命中");
                    log.accept("HTML_DRAW first=true scopes=2 sharedRender=true hit=" + x + "," + y);
                    check(vm.mouseClicked(x, y, 0), "点击未命中");
                    vm.mouseReleased(x, y, 0);
                }
                case 1 -> {
                    if (!"N2".equals(node.values().get("text"))) return false;
                    UpdateCounts.verify(root, "lua", 1, 1, log);
                    log.accept("HTML_LUA click=2");
                    held = page.acquire();
                    cssBinding = root.lua();
                    beforeCss = watches.get();
                    theme("#00ff00");
                }
                case 2 -> {
                    if (!"#00ff00".equals(node.values().get("color"))) return false;
                    check(cssBinding == root.lua() && beforeCss == watches.get(), "纯 CSS 换版重新绑定事件或分域");
                    var oldLabel = held.current().orElseThrow().nodes().get(1);
                    check(oldLabel.slots() == label.slots() && label.frame() == oldLabel.frame(), "未变化的兄弟被复制");
                    check("#ff0000".equals(held.current().orElseThrow().nodes().getFirst().values().get("color")), "旧 CSS 被覆盖");
                    held.close();
                    held = null;
                    UpdateCounts.verify(root, "css", 1, 0, log);
                    log.accept("HTML_COW sameRef=true sharedSibling=true pinnedView=true css=true");
                    write("card.html", "<template><text text='updated'/></template>");
                }
                case 3 -> {
                    if (!"updated".equals(root.rootList().getLast().nodes().getFirst().values().get("text"))) return false;
                    UpdateCounts.verify(root, "import", 1, 1, log);
                    write("amount.lua", "function add() return 5 end");
                    generation = root.generation();
                }
                case 4 -> {
                    if (root.generation() == generation) return false;
                    check(vm.mouseClicked(x, y, 0), "更新后丢失点击");
                    vm.mouseReleased(x, y, 0);
                }
                case 5 -> {
                    if (!"N7".equals(node.values().get("text"))) return false;
                    log.accept("HTML_IMPORT html=true lua=true accumulated=7");
                    write("main.html", PAGE.replace("count = 0", "count = )"));
                }
                case 6 -> {
                    if (view.lastError().isEmpty()) return false;
                    check("N7".equals(node.values().get("text")), "失败后未保留旧树");
                    write("main.html", PAGE.replace("N{{count}}", "OK{{count}}"));
                }
                case 7 -> {
                    if (view.lastError().isPresent() || !"OK7".equals(node.values().get("text"))) return false;
                    UpdateCounts.verify(root, "template", 1, 1, log);
                    log.accept("HTML_RECOVERY oldVisible=true main=true count=7");
                    second = DatabaseNetwork.ClientEvents.gui().create(List.of("html", "html-check"), arguments);
                    other = registry.page(captured).orElseThrow();
                    check(captured != context && captured.guiVmId() != context.guiVmId(), "界面键被复用");
                    command = root.lua().call("change");
                }
                case 8 -> {
                    if (!command.isDone()) return false;
                    if (command.error() != null) throw new AssertionError("页面指令失败", command.error());
                    if (!"changed".equals(label.values().get("text"))) return false;
                    check(root.rootList().size() == 1, "条件分域没有移除");
                    try (var viewB = other.acquire()) {
                        if (viewB.lastError().isPresent()) throw new AssertionError("第二个界面装载失败", viewB.lastError().get());
                        var b = viewB.current().orElse(null);
                        if (b == null) return false;
                        check(!b.lua().sharesRefWith(root.lua()) && "OK0".equals(b.nodes().getFirst().values().get("text"))
                                && "stable".equals(b.nodes().get(1).values().get("text")), "同页双开状态串页");
                    }
                    log.accept("HTML_DATA luaCommand=true implicitGui=true conditional=true isolated=true");
                    second.close();
                    second = null;
                    rows(false);
                }
                case 9 -> {
                    if (root.rootList().size() != 3) return false;
                    check("A".equals(root.rootList().get(1).nodes().getFirst().values().get("text")), "列表值未装配");
                    held = page.acquire();
                    rows(true);
                }
                case 10 -> {
                    if (!"B".equals(root.rootList().get(1).nodes().getFirst().values().get("text"))) return false;
                    var first = held.current().orElseThrow().rootList().get(1);
                    var last = root.rootList().getLast();
                    check(first.identity() == last.identity() && first.lua().sharesRefWith(last.lua())
                            && first.nodes().getFirst().identity() == last.nodes().getFirst().identity(), "行重排丢失节点或 Ref");
                    log.accept("HTML_FOR reorder=true sameScope=true sameRef=true");
                    held.close();
                    held = null;
                    generation = root.generation();
                    root.reloadForest().markNode(root, label, ReloadLevel.VALUE);
                    root.reloadForest().markNode(root, label, ReloadLevel.STYLE);
                }
                case 11 -> {
                    if (root.generation() == generation) return false;
                    UpdateCounts.verify(root, "forest", 1, 0, log);
                    generation = root.generation();
                    var store = DatabaseNetwork.client().get("html", RenderLayerStore.class).orElseThrow();
                    var current = store.read(context, null).orElseThrow();
                    current.get("label").orElseThrow().commitJava("only-one");
                    check(page.dataDirty().isDirty(), "原地提交没有通知当前页面");
                    log.accept("DATA_COMMIT field=label dirty=true sameObject=true");
                }
                case 12 -> {
                    if (!"only-one".equals(label.values().get("text"))) return false;
                    UpdateCounts.verify(root, "database", 1, 1, log);
                    generation = root.generation();
                    held = page.acquire();
                    duringUpdate.set(() -> {
                        try (var active = page.acquire()) {
                            var owner = active.current().orElseThrow();
                            owner.reloadForest().markNode(owner, owner.nodes().get(1), ReloadLevel.VALUE);
                        }
                    });
                    root.reloadForest().markNode(root, node, ReloadLevel.VALUE);
                }
                case 13 -> {
                    if (root.generation() == generation) return false;
                    check(duringUpdate.get() == null && root.reloadForest().size() == 1, "构建中登记的目标丢失");
                    generation = root.generation();
                    held.close();
                    held = null;
                }
                case 14 -> {
                    if (root.generation() == generation) return false;
                    UpdateCounts.verify(root, "deferred", 1, 0, log);
                    check(root.reloadForest().isEmpty(), "下一批未被确认");
                    generation = root.generation();
                    write("theme.css", "#action { color: #111111; display: invalid; }");
                }
                case 15 -> {
                    if (view.lastError().isEmpty()) return false;
                    check(root.generation() == generation && "#00ff00".equals(node.values().get("color")),
                            "排布失败污染了当前树");
                    check(!root.reloadForest().isEmpty(), "失败时未退回重载目标");
                    theme("#334455");
                }
                case 16 -> {
                    if (view.lastError().isPresent() || !"#334455".equals(node.values().get("color"))) return false;
                    check(!node.values().containsKey("display") && root.reloadForest().isEmpty(), "失败候选的数据残留");
                    log.accept("HTML_RETRY deferred=true rollback=true recovered=true");
                    write("theme.css", "#action { height: 18px; probe-paint: on; }");
                }
                case 17 -> {
                    if (node.values().containsKey("color")) return false;
                    UpdateCounts.verify(root, "css-remove", 1, 0, log);
                    command = root.rootList().get(1).lua().call("increase");
                }
                case 18 -> {
                    if (!command.isDone()) return false;
                    if (command.error() != null) throw new AssertionError("循环项调用失败", command.error());
                    var row = root.rootList().get(1);
                    if (!"1".equals(row.nodes().getLast().values().get("text"))) return false;
                    check("0".equals(root.rootList().getLast().nodes().getLast().values().get("text"))
                            && "OK7".equals(node.values().get("text")), "同名 Lua 字段在不同作用域之间串写");
                    UpdateCounts.verify(root, "scoped-lua", 1, 1, log);
                    write("theme.css", "#action { height: 18px; probe-paint: on; } #rows { text-align: right; }");
                }
                case 19 -> {
                    if (!"right".equals(root.nodes().get(4).values().get("text-align"))) return false;
                    for (var row : root.rootList().subList(1, 3)) {
                        check("right".equals(row.nodes().getFirst().slots().getFirst().source().property("text-align"))
                                && "left".equals(row.nodes().getLast().slots().getFirst().source().property("text-align")),
                                "宿主样式更新遗漏了子作用域或覆盖了子节点的显式声明");
                    }
                    // 只有宿主和两行中继承了该属性的文字需要更新。
                    UpdateCounts.verify(root, "alignment", 3, 0, log);
                    write("theme.css", "#action { height: 18px; probe-paint: on; }");
                }
                case 20 -> {
                    if (root.nodes().get(4).values().containsKey("text-align")) return false;
                    for (var row : root.rootList().subList(1, 3)) {
                        check(!row.nodes().getFirst().values().containsKey("text-align")
                                && "left".equals(row.nodes().getLast().values().get("text-align")),
                                "移除继承样式后残留旧值或丢失了显式声明");
                    }
                    UpdateCounts.verify(root, "alignment-remove", 3, 0, log);
                    log.accept("HTML_INHERIT reload=true removal=true explicitOverride=true");
                    return true;
                }
            }
            step++;
            waited = 0;
            return false;
        }
    }

    private void rows(boolean reversed) {
        var a = Map.of("key", "a", "label", "A");
        var b = Map.of("key", "b", "label", "B");
        page.submit(initial.with("visible", false).with("rows", reversed ? List.of(b, a) : List.of(a, b)));
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        if (held != null) held.close();
        if (second != null) second.close();
        vm.close();
        check(registry.page(context).isEmpty(), "关闭后仍存在 HTML 层");
        log.accept("HTML_CLOSE removed=true");
    }
}
