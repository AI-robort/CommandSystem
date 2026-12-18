package org.blackhuhu.commandsystem.gui_vm;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.gui.GuiGraphics;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.gui_vm.GuiRegistry.LayerInfo;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.backend.BackendRegistryImpl;
import org.blackhuhu.commandsystem.backend.command.CommandWatch;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.invoke.MethodHandles;
import java.lang.ref.Reference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromJava;

/** 检查界面绘制顺序、空输入处理、构造回滚和关闭。真实绘制由 runGuiClientCheck 覆盖。 */
public final class GuiVMCheck {
    private static final DataCodecRegistry CODEC = DataObjectTypeRegister.builtins().create();
    private static final List<String> events = new ArrayList<>();

    private static final class Layer implements RenderLayer {
        final String key;
        final RenderContext context;
        final DataObject data;
        int mouseX, mouseY;
        boolean failClose;
        Runnable onRender = () -> {};

        Layer(String key, RenderContext context, DataObject data) {
            this.key = key;
            this.context = context;
            this.data = data;
            check(!context.isOpen() && !context.hasLayer(key), "未完成构造的层已经可用");
            check("UNAVAILABLE".equals(context.execute("test").toCompletableFuture().join().get("code").orElseThrow().toJava(String.class)),
                    "构造期间执行了指令");
            var fromWorker = CompletableFuture.supplyAsync(() -> context.execute("test")).join();
            check("UNAVAILABLE".equals(fromWorker.toCompletableFuture().join().get("code").orElseThrow().toJava(String.class)),
                    "构造期间的工作线程绕过了检查");
        }

        @Override public void render(GuiGraphics graphics, int x, int y, float tick) {
            mouseX = x;
            mouseY = y;
            events.add("draw " + key);
            onRender.run();
        }
        @Override public void close() {
            check(!context.isOpen(), "清理层前未失效");
            events.add("close " + key);
            if (failClose) throw new IllegalStateException("cleanup " + key);
        }
    }

    public static void main(String[] args) {
        RenderSystem.initRenderThread();
        var backend = new BackendRegistryImpl(Side.CLIENT, CODEC, () -> Side.CLIENT,
                () -> { throw new AssertionError("不应使用服务端绑定"); });
        DataObject data = new org.blackhuhu.commandsystem.util.data_object.DataObject();
        backend.init(data);
        var gui = new GuiRegistryImpl(backend);
        var made = new ArrayList<Layer>();
        var attempts = new AtomicInteger();
        gui.registerRenderLayer(info("popup", 10), () -> (context, input) -> {
            var layer = new Layer("popup", context, input);
            layer.failClose = input.get("fail").isPresent();
            made.add(layer);
            return layer;
        });
        var old = gui.renderLayers();
        gui.registerRenderLayer(info("base", 10), () -> (context, input) -> {
            var layer = new Layer("base", context, input);
            made.add(layer);
            return layer;
        });
        gui.registerRenderLayer(info("retry", 20), () -> {
            if (attempts.incrementAndGet() == 1) throw new IllegalArgumentException("factory");
            return (context, input) -> new Layer("retry", context, input);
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
            checkInputIgnored(empty);
        }

        var failure = expect(IllegalStateException.class, () ->
                gui.create(List.of("retry", "popup", "base"), data.with("fail", fromJava(CODEC, true))));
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
        // 创建参数中的同名业务字段即使不是按键表也应原样交给工厂。
        var snapshot = data.with("keybindings", fromJava(CODEC, "opaque"));
        var vm = gui.create(List.of("base", "popup"), snapshot);
        var base = made.get(made.size() - 2);
        var popup = made.getLast();
        check(base.data == snapshot && popup.data == snapshot, "工厂没有收到原始业务快照");
        check(base.context == popup.context && !base.context.hasLayer("retry"), "把全局注册表当成了界面层列表");
        expect(IllegalStateException.class, () -> gui.create(List.of("duplicate"), data));
        check(base.context.isOpen(), "错误工厂影响了已有界面");
        checkInputIgnored(vm);
        vm.render(null, 15, 23, 0);
        check(base.mouseX == 15 && base.mouseY == 23 && popup.mouseX == 15 && popup.mouseY == 23,
                "绘制层未收到原始鼠标坐标");
        events("draw base", "draw popup");
        var reply = data.with("code", fromJava(CODEC, "SUCCESS")).with("message", fromJava(CODEC, "")).with("data", fromJava(CODEC, data));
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
        checkInputIgnored(vm);
        events("draw base", "close popup", "close base");
        gui.create(List.of("base"), data);
        gui.create(List.of("popup"), data.with("fail", fromJava(CODEC, true)));
        expect(IllegalStateException.class, gui::close);
        gui.close();
        events("close popup", "close base");
        expect(IllegalStateException.class, () -> gui.create(List.of(), data));
        System.out.println("GuiVMCheck passed");
    }

    private static void checkInputIgnored(GuiVM vm) {
        vm.setFocused(true);
        check(!vm.isFocused() && vm.getCurrentFocusPath() == null, "界面取得了焦点");
        check(!vm.keyPressed(65, 0, 0) && !vm.charTyped('文', 0) && !vm.keyReleased(65, 0, 0),
                "界面消费了键盘输入");
        vm.mouseMoved(3, 4);
        check(!vm.isMouseOver(3, 4) && !vm.mouseClicked(3, 4, 0)
                && !vm.mouseDragged(5, 6, 0, 2, 2) && !vm.mouseReleased(5, 6, 0)
                && !vm.mouseScrolled(3, 4, 0, 1), "界面消费了鼠标输入");
        vm.setFocused(false);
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
