package org.blackhuhu.commandsystem.subsystem.gui_vm;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gui.GuiGraphics;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.gui_vm.GuiRegistry.LayerInfo;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiKeyInput;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiKeyTarget;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.backend.command.BackendRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.backend.command.CommandWatch;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.invoke.MethodHandles;
import java.lang.ref.Reference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/** 在独立的渲染线程上检查输入路由、构造回滚和关闭。真实绘制由 runGuiClientCheck 覆盖。 */
public final class GuiVMCheck {
    private static final List<String> events = new ArrayList<>();

    private static final class Layer implements GuiKeyTarget {
        final List<GuiKeyInput> samples = new ArrayList<>();
        @Override public boolean onKeyInput(GuiKeyInput input) {
            samples.add(input);
            return !input.candidates().isEmpty();
        }

        final String key;
        final RenderContext context;
        boolean active = true;
        boolean failClose;
        Runnable onRender = () -> {};

        Layer(String key, RenderContext context) {
            this.key = key;
            this.context = context;
            check(!context.isOpen() && !context.hasLayer(key), "未完成构造的层已经可用");
            check("UNAVAILABLE".equals(context.execute("test").toCompletableFuture().join().getString("code")),
                    "构造期间执行了指令");
            var fromWorker = CompletableFuture.supplyAsync(() -> context.execute("test")).join();
            check("UNAVAILABLE".equals(fromWorker.toCompletableFuture().join().getString("code")),
                    "构造期间的工作线程绕过了检查");
        }

        @Override public boolean isActive() { return active; }
        @Override public void setActive(boolean active) { this.active = active; }
        @Override public void setFocused(boolean focused) {}
        @Override public boolean isFocused() { return false; }
        @Override public void render(GuiGraphics graphics, int x, int y, float tick) {
            events.add("draw " + key);
            onRender.run();
        }
        @Override public boolean isMouseOver(double x, double y) { return "base".equals(key); }
        @Override public void mouseMoved(double x, double y) { events.add("move " + key); }
        @Override public boolean mouseClicked(double x, double y, int button) {
            events.add("click " + key);
            active = false;
            return false;
        }
        @Override public boolean mouseReleased(double x, double y, int button) { return button == 2; }
        @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
            return x == 4 && y == 5 && button == 1 && dx == 8 && dy == 9;
        }
        @Override public boolean mouseScrolled(double x, double y, double dx, double dy) { return dx == 2 && dy == -3; }
        @Override public boolean keyPressed(int keyCode, int scanCode, int mods) { return keyCode == 65; }
        @Override public boolean keyReleased(int keyCode, int scanCode, int mods) { return scanCode == 20 && mods == 3; }
        @Override public boolean charTyped(char character, int mods) { return character == '文'; }
        @Override public void close() {
            check(!context.isOpen(), "清理层前未失效");
            events.add("close " + key);
            if (failClose) throw new IllegalStateException("cleanup " + key);
        }
    }

    public static void main(String[] args) {
        RenderSystem.initRenderThread();
        var codec = DataObjectTypeRegister.builtins().create();
        var backend = new BackendRegistryImpl(Side.CLIENT, codec, () -> Side.CLIENT,
                () -> { throw new AssertionError("不应使用服务端绑定"); });
        DataObject data = codec.builder().build();
        backend.init(data);
        var gui = new GuiRegistryImpl(backend);
        var made = new ArrayList<Layer>();
        var attempts = new AtomicInteger();
        gui.registerRenderLayer(info("popup", 10), () -> (context, input) -> {
            var layer = new Layer("popup", context);
            layer.failClose = input.get("fail").isPresent();
            made.add(layer);
            return layer;
        });
        var old = gui.renderLayers();
        gui.registerRenderLayer(info("base", 10), () -> (context, input) -> {
            var layer = new Layer("base", context);
            made.add(layer);
            return layer;
        });
        gui.registerRenderLayer(info("retry", 20), () -> {
            if (attempts.incrementAndGet() == 1) throw new IllegalArgumentException("factory");
            return (context, input) -> new Layer("retry", context);
        });
        gui.registerRenderLayer(info("duplicate", 30), () -> (context, input) -> made.getLast());
        check(old.size() == 1 && gui.renderLayers().firstEntry().getKey().equals("base"), "索引快照或同序号排序错误");
        expect(UnsupportedOperationException.class, old::clear);
        expect(IllegalStateException.class, () -> gui.create(List.of(), data));
        gui.init(data);
        expect(IllegalStateException.class, () -> gui.registerRenderLayer(info("late", 0), () -> null));
        expect(IllegalArgumentException.class, () -> gui.create(List.of("base", "bad"), data));
        expect(IllegalArgumentException.class, () -> gui.create(List.of("base", "base"), data));
        CompletableFuture.runAsync(() -> expect(IllegalStateException.class,
                () -> gui.create(List.of("base"), data))).join();
        check(made.isEmpty(), "校验完成前构造了层");
        try (var empty = gui.create(List.of(), data)) {
            check(!empty.keyPressed(65, 0, 0), "空界面消费了输入");
        }

        bindings(gui, data, made);
        var failure = expect(IllegalStateException.class, () ->
                gui.create(List.of("retry", "popup", "base"), data.with("fail", true)));
        check(failure.getMessage().contains("retry") && failure.getCause().getMessage().equals("factory")
                && failure.getSuppressed().length == 1 && !made.getLast().context.isOpen(), "回滚丢失异常或身份");
        events("close base", "close popup");
        try (var retry = gui.create(List.of("retry"), data)) {
            check(attempts.get() == 2, "未重试工厂构造");
        }
        events("close retry");

        try (var reversed = gui.create(List.of("popup", "base"), data)) {
            reversed.render(null, 0, 0, 0);
        }
        events("draw popup", "draw base", "close base", "close popup");
        var vm = gui.create(List.of("base", "popup"), data);
        var base = made.get(made.size() - 2);
        var popup = made.getLast();
        check(base.context == popup.context && !base.context.hasLayer("retry"), "把全局注册表当成了界面层列表");
        expect(IllegalStateException.class, () -> gui.create(List.of("duplicate"), data));
        check(base.context.isOpen(), "错误工厂影响了已有界面");
        check(!vm.isMouseOver(0, 0) && !vm.mouseClicked(0, 0, 0), "透明区的输入穿透");
        vm.mouseMoved(3, 4);
        check(vm.isMouseOver(0, 0) && vm.mouseReleased(3, 4, 2) && vm.mouseDragged(4, 5, 1, 8, 9)
                && vm.mouseScrolled(0, 0, 2, -3) && vm.keyPressed(65, 0, 0)
                && vm.keyReleased(65, 20, 3) && vm.charTyped('文', 0), "输入参数丢失");
        base.setActive(false);
        vm.setFocused(true);
        check(vm.isFocused() && !vm.keyPressed(65, 0, 0), "焦点改变了输入激活状态");
        vm.render(null, 0, 0, 0);
        events("click popup", "move base", "draw base", "draw popup");
        var reply = data.with("code", "SUCCESS").with("message", "").with("data", data);
        backend.registerCommand("watch", "remote", MethodHandles.dropArguments(
                MethodHandles.constant(DataObject.class, reply), 0, DataObject.class, DirtyMarkTransfer.class));
        var watch = (CommandWatch) base.context;
        var dirty = new DirtyMarkTransfer();
        check(watch.execute("watch", dirty).toCompletableFuture().join() == reply && watch.watching(dirty),
                "界面应沿用原上下文建立监听");
        var closed = new AtomicInteger();
        Runnable onClose = closed::incrementAndGet;
        watch.onClose(dirty, onClose);
        base.onRender = vm::close;
        vm.render(null, 0, 0, 0);
        vm.close();
        check(closed.get() == 1 && !watch.watching(dirty), "开始关闭界面时应立即注销监听且只通知一次");
        Reference.reachabilityFence(onClose);
        check(!vm.isFocused() && !vm.isMouseOver(0, 0), "关闭后仍有焦点");
        events("draw base", "close popup", "close base");
        gui.create(List.of("base"), data);
        gui.create(List.of("popup"), data.with("fail", true));
        expect(IllegalStateException.class, gui::close);
        gui.close();
        events("close popup", "close base");
        expect(IllegalStateException.class, () -> gui.create(List.of(), data));
        System.out.println("GuiVMCheck passed");
    }

    private static void bindings(GuiRegistryImpl gui, DataObject data, List<Layer> made) {
        var press = Map.of("key", "G", "state", "press");
        var shift = Map.of("key", "Shift", "state", "down");
        var table = data.with("test:first", List.of(press)).with("test:second", List.of(shift, press));
        for (var invalid : List.of(List.of(shift), List.of(press, press),
                List.of(press, Map.of("key", "H", "state", "drag")),
                List.of(Map.of("key", "unknown", "state", "press")),
                List.of(Map.of("key", "G", "state", "bad")))) {
            expect(IllegalArgumentException.class, () -> gui.create(List.of("base"),
                    data.with(GuiVM.KEYBINDINGS, table.with("test:bad", invalid))));
        }
        check(made.isEmpty(), "错误配置仍构造了渲染层");
        var setup = data.with(GuiVM.KEYBINDINGS, table);
        try (var first = gui.create(List.of("base", "popup"), setup);
             var other = gui.create(List.of("base"), setup)) {
            var base = made.get(made.size() - 3);
            var popup = made.get(made.size() - 2);
            first.keyPressed(340, 42, 1);
            check(first.keyPressed(71, 34, 1), "G 未命中");
            var down = popup.samples.getLast();
            check(down.type() == GuiKeyInput.Type.PRESS && down.isDown("Shift") && down.isDown("G")
                    && List.copyOf(down.candidates().keySet()).equals(List.of("test:first", "test:second")), "组合键顺序");
            expect(UnsupportedOperationException.class, () -> down.candidates().clear());
            expect(UnsupportedOperationException.class, () -> down.downKeys().clear());
            first.keyPressed(71, 34, 1);
            check(popup.samples.getLast().type() == GuiKeyInput.Type.REPEAT, "没有识别自动重复");
            other.keyPressed(71, 34, 0);
            check(made.getLast().samples.getLast().candidates().size() == 1, "不同 GuiVM 共用了按下集合");
            popup.setActive(false);
            first.keyReleased(71, 34, 1);
            check(popup.samples.getLast().type() == GuiKeyInput.Type.CANCEL && base.samples.isEmpty(), "换层未取消或松开串层");
            first.keyReleased(340, 42, 0);
            first.keyPressed(71, 34, 0);
            first.setFocused(false);
            check(base.samples.getLast().type() == GuiKeyInput.Type.CANCEL && down.isDown("G"), "失焦或快照失效");
        }
        events("close base", "close popup", "close base");
        made.clear();
    }

    private static LayerInfo info(String key, int order) { return new LayerInfo(key, order, "1", "test"); }

    private static void events(String... expected) {
        check(events.equals(List.of(expected)), "实际调用顺序 " + events);
        events.clear();
    }

    private static <T extends RuntimeException> T expect(Class<T> type, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException failure) {
            if (type.isInstance(failure)) return type.cast(failure);
            throw failure;
        }
        throw new AssertionError("应拒绝操作 " + type);
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
