package org.blackhuhu.commandsystem.gui_vm;

import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.gui_vm.MailFrame;
import org.blackhuhu.commandsystem.api.gui_vm.OperationFrame;
import org.blackhuhu.commandsystem.api.subsystem.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterComponent;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterCss;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterLayout;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterScope;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.GuiRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.CssProperty;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlComponent;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlRef;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.LayoutMethod;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.ScopeMethod;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.html.HtmlRegistryImpl;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.blackhuhu.commandsystem.gui_vm.GuiProbe.check;
import static org.blackhuhu.commandsystem.gui_vm.GuiProbe.expect;

/** 只随隔离的 GUI 检查加载。所有能力只验证注册，不提供实际 HTML 绘制。 */
final class HtmlProbe {
    private static final String KEY = "Html.Probe";
    private static int initialized;
    private static int constructed;

    @Version("1.9") @RegisterComponent("HTML.PROBE")
    static final class Rejected {}

    // 同一个类的四个声明各自独立选版。独立服务端不能解析 Screen 子类。
    @Version("1.10")
    @RegisterComponent(KEY)
    @RegisterCss(value = KEY, inherited = true, layouts = "html.probe")
    @RegisterLayout(value = KEY, order = 11, dependsOn = "title")
    @RegisterScope(KEY)
    static class Methods extends Screen implements HtmlComponent, CssProperty<String>, LayoutMethod, ScopeMethod {
        static { initialized++; }
        Methods() { super(Component.empty()); constructed++; }
        @Override public Instance create(FileNode node, Bindings bindings) { throw new AssertionError(); }
        @Override public String compute(String value) { throw new AssertionError(); }
        @Override public List<RenderFunction> render(String value) { throw new AssertionError(); }
        @Override public void layout(Box box) { throw new AssertionError(); }
        @Override public Binding create(FileNode node, String expression) { throw new AssertionError(); }
    }

    @Version("1") @RegisterLayout(value = "html.z", afterChildren = true, order = -1)
    static final class Last extends Methods {}

    @Version("1") @RegisterLayout(value = "html.b", order = 12)
    static final class Second extends Methods {}

    @Version("1") @RegisterLayout(value = "html.a", order = 12)
    static final class First extends Methods {}

    static final class Factory implements HtmlRef.Factory {
        @Override public HtmlRef create(GuiVM vm, DataObject data) {
            check(HtmlRegistryImpl.getInstance().getRef(vm).isEmpty(), "装配期间提前交付页面");
            return new Page();
        }
    }

    private static GuiVM incomplete;
    private static final class FailAfterHtml implements RenderLayer.Factory {
        @Override public RenderLayer create(GuiVM vm, DataObject data) {
            incomplete = vm;
            check(HtmlRegistryImpl.getInstance().getRef(vm).isEmpty(), "装配其他层时提前交付页面");
            throw new IllegalArgumentException("测试创建回滚");
        }
    }

    private static final class Page implements HtmlRef {
        int frames;
        boolean closed;
        @Override public void render(RenderFrame frame) { frames++; }
        @Override public void receiveMail(MailFrame frame) {}
        @Override public void operate(OperationFrame frame) {}
        @Override public void submit(DataObject data) { throw new AssertionError(); }
        @Override public Optional<View> getView() { return Optional.empty(); }
        @Override public Optional<Throwable> getLastError() { return Optional.empty(); }
        @Override public boolean isClosed() { return closed; }
        @Override public void close() { closed = true; }
    }

    private final HtmlRegistry html = HtmlRegistryImpl.getInstance();
    private final GuiVM first;
    private final GuiVM second;
    private final GuiVM other;
    private final HtmlRef firstPage;
    private final HtmlRef secondPage;

    HtmlProbe(GuiRegistry gui) {
        var options = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("build", "starter", "page", "main"));
        var data = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("html", options));
        check(html == HtmlRegistryImpl.getInstance(), "HTML 注册表未共享");
        check(html.css().declaration(KEY).orElseThrow().inherited(), "CSS 元数据丢失");
        var layout = html.layouts().declaration("HTML.PROBE").orElseThrow();
        check(layout.order() == 11 && layout.dependsOn()[0].equals("title"), "排布声明错误");
        check(html.components().keys().contains("html.probe") && html.scopes().keys().contains("html.probe"),
                "组件与作用域注册键相互覆盖");
        var keys = List.of("html.probe", "html.a", "html.b", "html.z");
        check(html.layouts().keys().stream().filter(keys::contains).toList().equals(keys),
                "排布阶段、顺序值或同序号的键顺序错误");
        check(initialized == 0 && constructed == 0, "查询声明时触发了类初始化");
        for (var table : List.of(html.components(), html.css(), html.layouts(), html.scopes())) {
            var method = table.get(KEY).orElseThrow();
            check(method instanceof Methods && method == table.get(KEY).orElseThrow(), "选版或实例复用错误");
        }
        check(initialized == 1 && constructed == 4, "未按表隔离缓存");
        gui.registerFactory("otherPage", 300, Factory.class);
        other = gui.create(List.of("otherPage"), data);
        check(html.getRef(other).isEmpty(), "误把其他键的页面当成 HTML 层");
        gui.registerFactory("failAfterHtml", 301, FailAfterHtml.class);
        expect(IllegalStateException.class, () -> gui.create(List.of(HtmlRegistry.KEY, "failAfterHtml"), data));
        check(incomplete != null && html.getRef(incomplete).isEmpty(), "失败页面仍可查到");
        first = gui.create(List.of(HtmlRegistry.KEY), data);
        second = gui.create(List.of(HtmlRegistry.KEY), data);
        firstPage = html.getRef(first).orElseThrow();
        secondPage = html.getRef(second).orElseThrow();
        check(!first.getKey().equals(second.getKey()), "不同 GuiVM 复用了 UUID");
        check(firstPage != secondPage, "两个界面共用了 HTML 页面");
    }

    void draw(RenderFrame frame) {
        first.render(frame);
        second.render(frame);
        firstPage.getLastError().ifPresent(error -> { throw new AssertionError("build 首个页面", error); });
        secondPage.getLastError().ifPresent(error -> { throw new AssertionError("build 第二个页面", error); });
        check(html.getRef(first).orElseThrow() == firstPage && html.getRef(second).orElseThrow() == secondPage,
                "跨帧查询换了页面");
    }

    void close() throws Exception {
        check(firstPage.getView().orElseThrow().getRoots().getFirst().getFileNode().getRoot().path().endsWith("main.html")
                && secondPage.getView().isPresent(), "未通过 build 及别名取得 HTML");
        firstPage.close();
        check(html.getRef(first).isEmpty() && html.getRef(second).isPresent(), "关闭一个页面影响了另一个页面");
        ((AutoCloseable) first).close();
        ((AutoCloseable) second).close();
        ((AutoCloseable) other).close();
        check(secondPage.isClosed() && html.getRef(second).isEmpty(), "界面关闭后页面仍可见");
    }
}
