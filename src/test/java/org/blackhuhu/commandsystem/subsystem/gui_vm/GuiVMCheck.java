package org.blackhuhu.commandsystem.subsystem.gui_vm;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gui.GuiGraphics;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.gui_vm.GuiRegistry.LayerInfo;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.api.gui_vm.input.*;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputFrame.Gesture;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputFrame.Phase;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputFrame.Type;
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

    /** 不依赖 HTML 的层。只声明命中身份和可处理的行为，不实现手势识别。 */
    private static final class Layer implements RenderLayer, GuiKeyTarget {
        final List<GuiInputFrame> samples = new ArrayList<>(), actions = new ArrayList<>();
        GuiInputRouter.Control control;
        GuiInputRouter delivery;
        boolean hover = true, focus, allowDouble;
        @Override public Object identity() { return this; }
        @Override public double dragThreshold() { return 4; }
        @Override public SampleSource sampleSource() { return null; }
        @Override public GuiActionHandler action(String name) {
            if ("test:double".equals(name) && !allowDouble) return null;
            return actions::add;
        }
        @Override public boolean onInput(GuiInputFrame input, GuiInputRouter router) {
            samples.add(input);
            if (input.type() == Type.CANCEL) onCancel.run();
            delivery = router;
            control = router.control();
            return router.dispatch(hover ? List.of(this) : List.of(), focus ? List.of(this) : List.of(), this::defaults);
        }

        final String key;
        final RenderContext context;
        boolean active = true;
        boolean failClose;
        Runnable onRender = () -> {};
        Runnable onCancel = () -> {};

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
        @Override public void render(GuiGraphics graphics, int x, int y, float tick) {
            events.add("draw " + key);
            onRender.run();
        }
        @Override public boolean isMouseOver(double x, double y) { return "base".equals(key); }
        private boolean defaults(GuiInputFrame frame) {
            check(frame.gesture() == Gesture.DEFAULT, "默认输入未经 GuiVM 打包");
            return switch (frame.type()) {
                case MOVE -> events.add("move " + key);
                case PRESS -> {
                    if (frame.mouseButton() < 0) yield frame.arguments().get("key").equals(65);
                    if (frame.mouseButton() != 0) yield true;
                    if (key.equals("base")) yield false;
                    events.add("click " + key);
                    active = false;
                    yield false;
                }
                case RELEASE -> frame.mouseButton() == 2 || frame.mouseButton() < 0
                        && frame.arguments().get("scanCode").equals(20) && frame.arguments().get("modifiers").equals(3);
                case DRAG -> frame.x() == 4 && frame.y() == 5 && frame.mouseButton() == 1
                        && frame.deltaX() == 8 && frame.deltaY() == 9;
                case SCROLL -> frame.deltaX() == 2 && frame.deltaY() == -3;
                case CHAR -> "文".equals(frame.arguments().get("character"));
                default -> false;
            };
        }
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
        targets(gui, data, made);
        try (var closing = gui.create(List.of("base", "popup"), data)) {
            var lower = made.get(made.size() - 2);
            var upper = made.getLast();
            upper.onCancel = closing::close;
            closing.mouseMoved(1, 2);
            upper.setActive(false);
            closing.mouseClicked(4, 5, 2);
            check(lower.samples.isEmpty() && !lower.context.isOpen(), "切层取消中关闭的界面仍向下层发送了输入");
        }
        events("move popup", "close popup", "close base");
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
        check(vm.mouseReleased(3, 4, 0) && base.samples.size() == 1, "旧层默认按键的松开串层");
        check(vm.isMouseOver(0, 0) && vm.mouseClicked(3, 4, 2) && vm.mouseReleased(3, 4, 2)
                && vm.mouseClicked(3, 4, 1) && vm.mouseDragged(4, 5, 1, 8, 9), "空配置默认鼠标输入丢失");
        var drag = base.samples.getLast();
        vm.mouseReleased(4, 5, 1);
        check(drag.id() == base.samples.getLast().id() && drag.startX() == 3 && drag.isDown("MouseRight")
                && !base.samples.getLast().isDown("MouseRight"), "默认拖动的编号或按键快照错误");
        check(vm.mouseScrolled(0, 0, 2, -3) && vm.keyPressed(65, 0, 0)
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
            check(down.type() == Type.PRESS && down.isDown("Shift") && down.isDown("G")
                    && List.copyOf(down.candidateActionKeys()).equals(List.of("test:first", "test:second")), "组合键顺序");
            expect(UnsupportedOperationException.class, () -> down.candidateActionKeys().clear());
            expect(UnsupportedOperationException.class, () -> down.downKeys().clear());
            first.keyPressed(71, 34, 1);
            check(popup.samples.getLast().type() == Type.REPEAT && popup.actions.size() == 1, "重复输入再次激活");
            var action = popup.actions.getFirst();
            check(action.actionKey().equals("test:second") && action.id() == down.id()
                    && action.isActivation() && action.phase() == Phase.BEGIN, "目标未收到按条件选定的行为帧");
            expect(IllegalStateException.class, () -> popup.delivery.dispatch(List.of(), List.of(), input -> false));
            other.keyPressed(71, 34, 0);
            check(made.getLast().samples.getLast().candidateActionKeys().size() == 1, "不同 GuiVM 共用了按下集合");
            popup.setActive(false);
            first.keyReleased(71, 34, 1);
            check(popup.samples.getLast().type() == Type.CANCEL && popup.actions.size() == 2
                    && popup.actions.getLast().phase() == Phase.CANCEL && base.samples.isEmpty(), "换层未取消或松开串层");
            first.keyReleased(340, 42, 0);
            first.keyPressed(71, 34, 0);
            popup.control.cancel();
            check(base.actions.size() == 1 && base.actions.getFirst().id() > action.id(), "旧控制入口取消了新层或复用了编号");
            first.setFocused(false);
            check(base.samples.getLast().type() == Type.CANCEL && down.isDown("G"), "失焦或快照失效");
        }
        events("close base", "close popup", "close base");
        made.clear();
    }

    private static void targets(GuiRegistryImpl gui, DataObject data, List<Layer> made) {
        var table = data.with("test:short", List.of(Map.of("key", "MouseLeft", "state", "short")))
                .with("test:double", List.of(Map.of("key", "MouseLeft", "state", "double")))
                .with("test:drag", List.of(Map.of("key", "MouseLeft", "state", "drag")))
                .with("test:keyboard", List.of(Map.of("key", "G", "state", "press")));
        try (var vm = gui.create(List.of("base"), data.with(GuiVM.KEYBINDINGS, table))) {
            var layer = made.getLast();
            check(vm.mouseClicked(1, 1, 0) && vm.mouseReleased(1, 1, 0)
                    && layer.actions.size() == 1 && layer.actions.getFirst().gesture() == Gesture.SHORT,
                    "其他目标的双击阻塞了普通按钮");
            layer.allowDouble = true;
            vm.mouseClicked(1, 1, 0);
            vm.mouseReleased(1, 1, 0);
            check(layer.actions.size() == 1, "双击确认前触发短按");
            vm.mouseClicked(1, 1, 0);
            vm.mouseReleased(1, 1, 0);
            check(layer.actions.size() == 2 && layer.actions.getLast().gesture() == Gesture.DOUBLE, "非 HTML 双击");
            vm.mouseClicked(1, 1, 0);
            vm.mouseDragged(3, 1, 0, 2, 0);
            check(layer.actions.size() == 2, "未到目标阈值就开始拖动");
            vm.mouseDragged(6, 1, 0, 3, 0);
            var drag = layer.actions.getLast();
            check(drag.gesture() == Gesture.DRAG && drag.phase() == Phase.BEGIN, "非 HTML 拖动");
            layer.control.remap(old -> old);
            vm.mouseDragged(8, 1, 0, 2, 0);
            check(layer.actions.getLast().phase() == Phase.UPDATE && layer.actions.getLast().id() == drag.id(),
                    "更新后丢失原手势");
            layer.control.remap(old -> null);
            vm.mouseReleased(8, 1, 0);
            check(layer.actions.size() == 5 && layer.actions.getLast().phase() == Phase.CANCEL, "删除目标未取消或重复结束");
            // 双击等待中的目标被移除，下一次点击不能和它组合。
            vm.mouseClicked(1, 1, 0);
            vm.mouseReleased(1, 1, 0);
            layer.control.remap(old -> null);
            vm.mouseClicked(1, 1, 0);
            vm.mouseReleased(1, 1, 0);
            check(layer.actions.size() == 5, "已删除目标参与了下一次双击");
            layer.control.remap(old -> null);
            layer.hover = false;
            layer.focus = true;
            check(!vm.mouseClicked(50, 50, 0) && !vm.mouseReleased(50, 50, 0)
                    && layer.actions.size() == 5, "鼠标误投给焦点目标");
            check(vm.keyPressed(71, 34, 0) && layer.actions.getLast().actionKey().equals("test:keyboard"), "键盘焦点失效");
        }
        check(made.getLast().actions.getLast().phase() == Phase.CANCEL, "关闭界面未收回手势");
        try (var empty = gui.create(List.of("base"), data.with(GuiVM.KEYBINDINGS, data))) {
            var layer = made.getLast();
            check(empty.keyPressed(65, 0, 0) && empty.keyReleased(65, 20, 3), "显式空表丢失默认输入");
            var press = layer.samples.getFirst();
            check(press.gesture() == Gesture.DEFAULT && press.candidateActionKeys().isEmpty()
                    && press.id() == layer.samples.getLast().id() && layer.actions.isEmpty(), "空表未使用统一输入帧");
        }
        events("close base", "close base");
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
