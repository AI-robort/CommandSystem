package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.CssProperty;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.LayoutMethod;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterComponent;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterCss;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterLayout;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterScope;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.gui_vm.GuiRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.html.HtmlRegistryImpl;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.blackhuhu.commandsystem.api.VersionRegistrationCheck.read;

/** 使用真实 FML 扫描结果驱动注册、失败回滚和重新装配，无需游戏窗口。 */
public final class HtmlRegistrationCheck {
    private static final AtomicInteger initializations = new AtomicInteger();
    private static final AtomicInteger attempts = new AtomicInteger();

    static class Step implements LayoutMethod {
        @Override public void layout(Box box) { throw new AssertionError("注册阶段不能执行排布"); }
    }

    @Version("1") @RegisterLayout("flow") static final class WrongType {}
    @Version("2") @RegisterLayout("FLOW") abstract static class AbstractStep extends Step {}
    @Version("3") @RegisterLayout("Flow") static final class NoConstructor extends Step {
        NoConstructor(int ignored) {}
    }
    @Version("4") @RegisterLayout(value = "Flow", dependsOn = {"width", "height"})
    static final class Winner extends Step {
        static { initializations.incrementAndGet(); }
        Winner() {
            if (attempts.incrementAndGet() == 1) throw new IllegalArgumentException("first");
        }
    }

    @RegisterLayout("missing") static final class Missing extends Step {}
    @Version(" ") @RegisterLayout("blank") static final class Blank extends Step {}
    @Version("10") @RegisterLayout("flow") static final class ServerOnly {}

    static class Style implements CssProperty<String> {
        @Override public String compute(String value) { return value; }
        @Override public List<RenderFunction> render(String value) { return List.of(); }
    }

    @Version("2") @RegisterCss(value = "style", layouts = "unknown") static final class BadLayout extends Style {}
    @Version("3") @RegisterCss(value = "Style", layouts = "BOX") static final class Valid extends Style {}

    @Version("1") @RegisterLayout(value = "box", dependsOn = "bad key")
    static class BadDependency extends Step {}
    @Version("2") @RegisterLayout(value = "Box", dependsOn = "local")
    static final class Layout extends BadDependency {}

    public static void main(String[] args) throws Exception {
        var rules = RegistryScan.rules();
        var expected = Set.of(RegisterComponent.class.getName(), RegisterCss.class.getName(),
                RegisterLayout.class.getName(), RegisterScope.class.getName());
        var htmlRules = rules.keySet().stream().filter(name -> name.startsWith(RegisterCss.class.getPackageName() + ".")).toList();
        check(Set.copyOf(htmlRules).equals(expected), "HTML 注册规则不符 " + htmlRules);
        RegistryScan.scan(read(ServerOnly.class), Dist.DEDICATED_SERVER, "server", rules);
        RegistryScan.scan(read(Missing.class, Blank.class), Dist.CLIENT, "test", rules);
        // 每次用同键更高版本纠正上次的非法声明。任何失败都不能留下半张表。
        for (Class<?> type : List.of(WrongType.class, AbstractStep.class, NoConstructor.class)) {
            RegistryScan.scan(read(type), Dist.CLIENT, "test", rules);
            rejectStartup();
        }
        RegistryScan.scan(read(Winner.class, BadLayout.class), Dist.CLIENT, "test", rules);
        rejectStartup();
        RegistryScan.scan(read(Valid.class, BadDependency.class), Dist.CLIENT, "test", rules);
        rejectStartup();
        RegistryScan.scan(read(Layout.class), Dist.CLIENT, "test", rules);
        GuiRegistryImpl.Lifecycle.start();
        var registry = HtmlRegistryImpl.getInstance();
        var layouts = registry.layouts();
        check(layouts.keys().equals(Set.of("box", "flow")), "排布键选版错误");
        check(registry.css().get("STYLE").orElseThrow() instanceof Valid, "属性选版或前向引用错误");
        check(layouts.get("unknown").isEmpty() && layouts.declaration("unknown").isEmpty(), "未知排布键未返回空");
        var dependencies = layouts.declaration("FLOW").orElseThrow().dependsOn();
        dependencies[0] = "changed";
        check(layouts.declaration("flow").orElseThrow().dependsOn()[0].equals("width"), "注解数组泄漏");
        expect(IllegalStateException.class, () -> layouts.register(Winner.class));
        expect(UnsupportedOperationException.class, () -> layouts.keys().remove("flow"));
        expect(NullPointerException.class, () -> layouts.get(null));
        for (var invalid : List.of("", "  ", " x", "x y", "x\ty", "x\u3000y")) {
            expect(IllegalArgumentException.class, () -> layouts.get(invalid));
            expect(IllegalArgumentException.class, () -> registry.css().declaration(invalid));
        }
        check(initializations.get() == 0 && attempts.get() == 0, "只查询元数据时初始化了类");
        expect(IllegalStateException.class, () -> layouts.get("Flow"));
        var barrier = new CyclicBarrier(12);
        List<Future<LayoutMethod>> calls = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < barrier.getParties(); i++) calls.add(pool.submit(() -> {
                barrier.await(10, TimeUnit.SECONDS);
                return layouts.get("FLOW").orElseThrow();
            }));
            var first = calls.getFirst().get(10, TimeUnit.SECONDS);
            for (var call : calls) check(call.get(10, TimeUnit.SECONDS) == first, "并发查询构造了多个实例");
            check(initializations.get() == 1 && attempts.get() == 2, "失败重试或缓存错误");
            GuiRegistryImpl.Lifecycle.stop();
            expect(IllegalStateException.class, () -> layouts.get("flow"));
            GuiRegistryImpl.Lifecycle.start();
            check(HtmlRegistryImpl.getInstance().layouts().get("flow").orElseThrow() != first, "跨客户端复用了实例");
        } finally {
            GuiRegistryImpl.Lifecycle.stop();
        }
        System.out.println("HTML registration: four tables, validation, rollback, metadata, retry, concurrency and restart passed");
    }

    private static void rejectStartup() {
        expect(IllegalArgumentException.class, GuiRegistryImpl.Lifecycle::start);
        expect(IllegalStateException.class, GuiRegistryImpl::getInstance);
        expect(IllegalStateException.class, HtmlRegistryImpl::getInstance);
    }

    private static void expect(Class<? extends RuntimeException> type, Runnable call) {
        try { call.run(); }
        catch (RuntimeException error) {
            if (type.isInstance(error)) return;
            throw error;
        }
        throw new AssertionError("预期抛出 " + type.getSimpleName());
    }

    private static void check(boolean success, String reason) {
        if (!success) throw new AssertionError(reason);
    }
}
