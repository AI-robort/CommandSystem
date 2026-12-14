package org.blackhuhu.commandsystem.api;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gui.GuiGraphics;
import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.gui_vm.GuiRegistry;
import org.blackhuhu.commandsystem.api.gui_vm.RegisterGuiModule;
import org.blackhuhu.commandsystem.api.gui_vm.RegisterRenderLayer;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputFrame;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputRouter;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.GuiMethodRegister;
import org.blackhuhu.commandsystem.subsystem.backend.command.BackendRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 走 FML 注解扫描、版本选择和实际 GUI 装配。独立 JVM 中只构造界面，不执行绘制。 */
public final class GuiRegistrationCheck {
    private static int modules, factories, layers;

    // 落选类故意不实现契约。只有胜出类才参与装配校验。
    @Version("1.9") @RegisterGuiModule(key = "html") @RegisterRenderLayer(key = "html", order = -20)
    private static final class Old {}

    @Version("2") @RegisterGuiModule(key = "html")
    private static final class Resources implements Module {
        DataObject initial;
        boolean failSave, saved;
        private Resources() { modules++; }
        @Override public void init(DataObject data) { initial = data; }
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
        @Override public void saveOnRelease() {
            if (failSave) throw new IllegalStateException("save failed");
            saved = true;
        }
        @Override public boolean release(String key) { return false; }
    }

    @Version("1.10") @RegisterRenderLayer(key = "html", order = 300)
    private static class Page implements RenderLayer.Factory {
        private Page() { factories++; }
        @Override public RenderLayer create(RenderContext context, DataObject data) {
            layers++;
            return new RenderLayer() {
                @Override public void render(GuiGraphics graphics, int x, int y, float partialTick) {}
                @Override public boolean isActive() { return false; }
                @Override public void setActive(boolean active) {}
                @Override public boolean isMouseOver(double x, double y) { return false; }
                @Override public boolean onInput(GuiInputFrame frame, GuiInputRouter router) { return false; }
                @Override public void close() {}
            };
        }
    }

    @Version("1") @RegisterRenderLayer(key = "HTML", order = -5)
    private static final class Other extends Page {}

    @RegisterRenderLayer(key = "missing", order = 0)
    private static final class MissingVersion extends Page {}

    @Version("1") @RegisterRenderLayer(key = "bad", order = 0)
    private static final class BadConstructor extends Page {
        BadConstructor(int argument) {}
    }

    @Version("1") @RegisterGuiModule(key = "bad")
    private static final class BadModule {}

    public static void main(String[] args) throws Exception {
        if (!RenderSystem.isOnRenderThread()) RenderSystem.initRenderThread();
        var objects = DataObjectTypeRegister.builtins().create();
        var backend = new BackendRegistryImpl(Side.CLIENT, objects, () -> Side.CLIENT,
                () -> { throw new AssertionError("客户端不能取得服务端账号"); });
        var data = objects.builder().build();
        backend.init(data);
        var bridge = new GuiMethodRegister();
        scan(bridge, Dist.CLIENT, "base", Old.class, Other.class);
        scan(bridge, Dist.CLIENT, "addon", Resources.class, Page.class, MissingVersion.class);
        scan(bridge, Dist.DEDICATED_SERVER, "server", BadModule.class, BadConstructor.class);
        try (var gui = bridge.create(backend); var second = bridge.create(backend)) {
            gui.init(data);
            second.init(data);
            check(List.copyOf(gui.renderLayers().values()).equals(List.of(
                    new GuiRegistry.LayerInfo("HTML", -5, "1", "base"),
                    new GuiRegistry.LayerInfo("html", 300, "1.10", "addon"))), "层声明或版本来源错误");
            check(gui.has("html", Module.class) && !gui.has("HTML", Module.class), "模块与层共用了注册表");
            check(modules == 0 && factories == 0, "装配、初始化和查询不应构造实例");
            var resources = (Resources) gui.get("html", Module.class).orElseThrow();
            check(resources.initial == data && modules == 1 && factories == 0, "模块初始化数据或懒加载错误");
            try (var a = gui.create(List.of("html"), data); var b = gui.create(List.of("html"), data)) {
                check(a.id() != b.id() && factories == 1 && layers == 2, "同一客户端应共享工厂并独立构造层");
                check(!gui.release("html"), "界面存活时释放了共享模块");
            }
            check(gui.get("html", Module.class).orElseThrow() == resources, "关闭界面释放了共享模块");
            try (var ignored = second.create(List.of("html"), data)) {
                check(factories == 2 && second.get("html", Module.class).orElseThrow() != resources,
                        "不同运行时共用了工厂或模块");
            }
        }
        var cleanup = bridge.create(backend);
        cleanup.registerGuiModule("other", new ModuleHandle<>(Resources.class));
        cleanup.init(data);
        var first = (Resources) cleanup.get("html", Module.class).orElseThrow();
        var other = (Resources) cleanup.get("other", Module.class).orElseThrow();
        first.failSave = true;
        try {
            cleanup.close();
            throw new AssertionError("没有报告模块保存失败");
        } catch (IllegalStateException expected) {
            check(expected.getMessage().contains("html") && other.saved, "一个模块保存失败阻断了其他模块的清理");
        }
        for (var type : List.of(BadConstructor.class, BadModule.class)) {
            var invalid = new GuiMethodRegister();
            scan(invalid, Dist.CLIENT, "invalid", type);
            try {
                invalid.create(backend);
                throw new AssertionError("未校验胜出类 " + type);
            } catch (IllegalArgumentException expected) {
                check(expected.getMessage().contains(type.getName()) && expected.getCause() != null, "装配错误缺少类名或原因");
            }
        }
        System.out.println("GuiRegistrationCheck passed");
    }

    private static void scan(GuiMethodRegister bridge, Dist dist, String modId, Class<?>... types) throws Exception {
        AutoRegistry.scan(VersionRegistrationCheck.read(types), dist, modId, Map.of(
                RegisterGuiModule.class.getName(), bridge, RegisterRenderLayer.class.getName(), bridge));
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
