package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.sub_system.html.file.ElementData;
import org.blackhuhu.commandsystem.api.sub_system.html.layout.LayoutPhase;
import org.blackhuhu.commandsystem.api.sub_system.html.register.HtmlRegister.*;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderTreeBuffer;
import org.blackhuhu.commandsystem.auto_register.database.HtmlLayerStore;
import org.blackhuhu.commandsystem.auto_register.html.*;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.HtmlModule;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.Publication;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree.render.BasicText;
import org.blackhuhu.commandsystem.auto_register.file_web.*;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;

/** 不启动游戏就能覆盖的注册、编译和身份边界。游戏检查另走 FML / GuiVM / Lua 真实链路。 */
public final class HtmlCheck {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void reject(Class<? extends Throwable> expected, Runnable action) {
        try { action.run(); }
        catch (Throwable failure) {
            if (expected.isInstance(failure)) return;
            throw new AssertionError(failure);
        }
        throw new AssertionError("应拒绝 " + expected);
    }

    private static HtmlModule registry() {
        var registry = new HtmlModule();
        var constructed = new AtomicInteger();
        check(registry.register("TeXt", "1", HtmlComponents.Text.class, HtmlComponents.Text::new), "组件");
        check(registry.register("div", "1", HtmlComponents.Div.class, HtmlComponents.Div::new), "div");
        check(registry.register("slot", "1", HtmlComponents.Slot.class, HtmlComponents.Slot::new), "slot");
        check(!registry.register("TEXT", "1", HtmlStyles.Style.class, HtmlStyles.Style::new), "主键冲突");
        check(!registry.register("future", "99", HtmlStyles.Style.class, HtmlStyles.Style::new), "未来版本");
        check(registry.register("text", "1", BasicRenders.Text.class, () -> {
            constructed.incrementAndGet();
            return new BasicRenders.Text();
        }), "独立绘制域");
        check(registry.register("gate", "1", ScopeMethods.Conditional.class, ScopeMethods.Conditional::new), "分域");
        check(registry.register("html", "1", GuiPageLua.class, GuiPageLua::new), "页面载体");
        check(registry.register(new Registration(Domain.EVENT, "onclick", "1", HtmlEvents.Click.class, "test",
                0, null, List.of("x","y"), ""), HtmlEvents.Click::new), "事件");
        for (var key : List.of("test-b", "test-a")) {
            registry.register(new Registration(Domain.LAYOUT, key, "1", BasicLayouts.Measure.class, "test",
                    2, LayoutPhase.MEASURE, List.of(), ""), BasicLayouts.Measure::new);
        }
        reject(IllegalArgumentException.class, () -> registry.register("scope", "1",
                ScopeMethods.Conditional.class, ScopeMethods.Conditional::new));
        reject(IllegalArgumentException.class, () -> registry.register(new Registration(Domain.EVENT,
                "bad", "1", HtmlEvents.Click.class, "test", 0, null, List.of("local"), ""), HtmlEvents.Click::new));
        registry.freeze();
        registry.freeze();
        reject(IllegalStateException.class, () -> registry.register("x","1", HtmlComponents.Text.class, HtmlComponents.Text::new));
        check(registry.layoutRegistrations(List.of("test-b", "test-b", "test-a")).stream().map(Registration::key)
                .toList().equals(List.of("test-a", "test-b")), "布局去重顺序");
        check(registry.isScope("slot") && registry.registration(Domain.RENDER, "text") != null && constructed.get() == 0,
                "查询元数据时不应实例化");
        check(registry.render("text") == registry.render("TEXT") && constructed.get() == 1, "共享绘制");
        check(registry.pageLua("html") != registry.pageLua("html"), "独立载体");
        return registry;
    }

    private static void templates(HtmlModule registry) throws Exception {
        var factory = new HtmlFileNodeFactory(() -> registry);
        var compiler = new SimpleHtmlCompiler();
        String path = "CustomGuiSetting:html_check/main.html";
        String source = """
                <import path="a.css"/><import path="lib.lua" as="helper"/>
                <lua>import "more.lua" as more
                count = 0</lua>
                <template><div scope="Outer" gate="visible" onclick="count = count + x">
                    <text text="ok"/>
                </div><div gate="other"/><slot/></template>
                """;
        var parsed = factory.parse(path, source.getBytes(StandardCharsets.UTF_8));
        var el = (ElementData) parsed.template().children().getFirst();
        check(el.scopeId().equals("outer") && el.watchExpressions().equals(Map.of("gate","visible"))
                && !el.attrs().containsKey("gate") && !el.attrs().containsKey("scope"), "编译指令泄漏");
        check(factory.imports(parsed).equals(List.of("a.css","lib.lua","more.lua")), "文件依赖顺序");
        var file = compiler.compile(registry, parsed, List.of(), null);
        check(file.template("div:0") == file.template("@outer") && file.template("div:1") != null
                && file.template("slot:0") != null && file.template("") == file.mainTemplate(), "模板表或作用域别名");
        var event = file.eventSources().getFirst();
        check(file.eventSources().size() == 1 && file.mainTemplate().nodes().getFirst().events().get("onclick") == event
                && file.luaSource().contains("_ENV[\"" + event.functionKey() + "\"] = function(x, y, ...)")
                && file.luaInput().imports().equals(Map.of("lib.lua","helper","more.lua","more")), "事件或脚本依赖");
        var css = new CssFileNodeFactory().parse("a.css", "div { color:red; }".getBytes(StandardCharsets.UTF_8));
        var next = compiler.compile(registry, parsed, List.of(css), file);
        check(next.mainTemplate() == file.mainTemplate() && next.luaStamp().same(file.luaStamp())
                && next.eventSources().getFirst() == event && !next.cssStamp().same(file.cssStamp()), "样式更新重编译事件");
        check(compiler.compile(registry, parsed, List.of(css), next) == next, "空更新未复用");
        var edited = factory.parse(path, source.replace("text=\"ok\"", "text=\"changed\"").getBytes(StandardCharsets.UTF_8));
        var patched = compiler.compile(registry, edited, List.of(css), next);
        var template = (SimpleHtmlCompiler.Tree) patched.template("@outer");
        check(template.changes().base.same(next.template("@outer").stamp()) && template.changes().items.size() == 1
                && !template.changes().reorder && patched.mainTemplate().nodes().getLast() == next.mainTemplate().nodes().getLast(),
                "单节点编辑错误扩展到兄弟模板");
        var inserted = factory.parse(path, source.replace("<slot/>", "<text text=\"extra\"/><slot/>").getBytes(StandardCharsets.UTF_8));
        var moved = compiler.compile(registry, inserted, List.of(css), next);
        check(((SimpleHtmlCompiler.Tree) moved.mainTemplate()).changes().reorder
                && moved.mainTemplate().nodes().getLast() == next.mainTemplate().nodes().getLast(), "插入节点导致未改动声明重建");
        var conflict = factory.parse(path, source.replace("gate=\"other\"", "scope=\"outer\"").getBytes(StandardCharsets.UTF_8));
        reject(IllegalArgumentException.class, () -> compiler.compile(registry, conflict, List.of(), next));
        reject(UnsupportedOperationException.class, () -> file.templates().put("fake", file.mainTemplate()));
    }

    private static final class Context implements RenderContext {
        boolean open;
        @Override public int guiVmId() { return 1; }
        @Override public boolean isOpen() { return open; }
        @Override public boolean hasLayer(String key) { return open && key.equals("html"); }
        @Override public CompletionStage<DataObject> execute(String input) { throw new AssertionError(input); }
    }
    private static void identity() {
        var store = new HtmlLayerStore();
        var a = new Context();
        var b = new Context();
        var data = DataObjectTypeRegister.builtins().create().builder().put("label", "first").build();
        store.attach(a, data);
        check(!store.submit(a, data), "界面创建时不能写");
        a.open = true;
        b.open = true;
        var dirty = new DirtyMarkTransfer();
        check(store.read(a, dirty).isPresent() && !store.submit(b, data), "同编号不同身份");
        check(store.submit(a, data) && !dirty.isDirty(), "重复写入触发监听");
        data.get("label").orElseThrow().commitJava("published");
        check(dirty.markClean(), "原地提交未通知页面");
        check(store.submit(a, data.with("label", "next")) && dirty.markClean(), "未通知页面");
        data.get("label").orElseThrow().commitJava("retired");
        check(!dirty.isDirty(), "旧数据提交污染新页面");
        var requests = new DisplayRequests(a);
        var first = requests.openSource();
        var second = requests.openSource();
        var id = net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("test", "request");
        second.replace(id, data.with("label", "second"));
        first.replace(id, data);
        var snapshot = requests.snapshot();
        first.close();
        check(snapshot.requests().get(id).getFirst() == data && requests.snapshot().requests().get(id).size() == 1,
                "组件请求顺序或快照失效");
        requests.close();
        reject(IllegalStateException.class, () -> second.replace(id, data));
        store.detach(a);
        store.attach(b, data);
        store.detach(a);
        check(store.read(b, null).orElseThrow() == data && store.read(a, null).isEmpty(), "旧上下文删除了新记录");
    }
    private static void buffer(HtmlModule registry) {
        var released = new AtomicInteger();
        var buffer = new PageBuffer(registry, released::incrementAndGet);
        var job = buffer.begin().orElseThrow();
        check(job.base().isEmpty() && buffer.begin().isEmpty(), "重复分配候选");
        reject(IllegalStateException.class, job::forkRoot);
        job.report(1, OptionalLong.of(2));
        reject(IllegalArgumentException.class, () -> job.report(0, OptionalLong.of(2)));
        var failure = new IllegalArgumentException("bad");
        job.fail(failure);
        try (var view = buffer.acquire()) {
            check(view.current().isEmpty() && view.lastError().orElseThrow() == failure
                    && view.progress().phase() == RenderTreeBuffer.Phase.FAILED, "失败候选被发布");
        }
        var next = buffer.begin().orElseThrow();
        job.cancel();
        check(!next.cancelled() && next.generation() > job.generation(), "迟到通知影响了下一批");
        buffer.close();
        next.cancel();
        buffer.close();
        check(released.get() == 1, "重复释放");
        reject(IllegalStateException.class, buffer::acquire);
    }

    private static void textHeight() {
        BasicText.configureMetrics(new BasicText.Metrics() {
            @Override public int width(String text) { return text.codePointCount(0, text.length()) * 6; }
            @Override public int lineHeight() { return 9; }
        });
        try {
            var text = new BasicRenders.Text();
            for (String mode : List.of("normal", "pre-wrap")) {
                var value = new SimpleRenderNode.Value("控制包选择页", Map.of("font-size", "18px", "white-space", mode),
                        null, null, Publication.revision(), null);
                check(text.minWidth(0, value) <= 36 && text.minHeight(36, value) == 36
                        && text.minHeight(72, value) == 18, "可换行文字应按有效宽度撑高 " + mode);
            }
            var fixed = new SimpleRenderNode.Value("abcdef", Map.of("white-space", "nowrap", "text-overflow", "clip"),
                    null, null, Publication.revision(), null);
            check(text.minWidth(0, fixed) == 36 && text.minHeight(18, fixed) == 9, "显式禁止换行时须保留整行宽度");
        } finally {
            BasicText.configureMetrics(null);
        }
    }

    public static void main(String[] args) throws Exception {
        var registry = registry();
        templates(registry);
        identity();
        buffer(registry);
        textHeight();
        System.out.println("HtmlCheck OK");
    }
}
