package org.blackhuhu.commandsystem.gui_vm;

import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.gui_vm.MailFrame;
import org.blackhuhu.commandsystem.api.gui_vm.OperationFrame;
import org.blackhuhu.commandsystem.api.gui_vm.RegisterRenderLayer;
import org.blackhuhu.commandsystem.api.subsystem.lua.LuaPrivateFunctionTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.GuiRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.LuaFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ClientManager;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** 只随测试模组加载，所有创建和调用均经过正式注册表及界面。 */
final class GuiProbe {
    static int factories;
    static int layers;
    private final List<String> events = new ArrayList<>();
    private final String middle;
    private final String top;
    private GuiVM vm;
    private DataObject initial;
    private RenderFrame frame;
    private final OperationFrame operation = new Input("test.click", message("click"));
    private int draws;
    private LuaFunction sender;

    GuiProbe(String middle, String top) {
        this.middle = middle;
        this.top = top;
    }

    private record Input(String getKey, DataObject getData) implements OperationFrame {}

    private static DataObject message(String value) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("value", value));
    }

    private static String value(DataObject message) {
        return message.get("value").orElseThrow().toJava(String.class);
    }

    static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    static <T extends RuntimeException> T expect(Class<T> type, Runnable call) {
        try { call.run(); }
        catch (RuntimeException failure) {
            if (type.isInstance(failure)) return type.cast(failure);
            throw failure;
        }
        throw new AssertionError("预期抛出 " + type.getSimpleName());
    }

    // 旧版既没有工厂接口，顺序也不同。装配时解析落选类就会报错。
    @Version("1.9") @RegisterRenderLayer(key = "base", order = 100)
    static final class Losing {}

    @Version("1.10") @RegisterRenderLayer(key = "base", order = -10)
    static final class Base extends Factory { Base() { super("base"); } }

    @Version("1.0") @RegisterRenderLayer(key = "left", order = 0)
    static final class Left extends Factory { Left() { super("left"); } }

    static final class Right extends Factory { Right() { super("right"); } }

    static final class NoDefault extends Factory { NoDefault(String key) { super(key); } }

    private static int attempts;

    @Version("1.0") @RegisterRenderLayer(key = "retry", order = 0)
    static final class Retry extends Factory {
        Retry() {
            super("retry");
            if (++attempts == 1) throw new IllegalStateException("first attempt");
        }
    }

    abstract static class Factory implements RenderLayer.Factory {
        final String key;
        Factory(String key) { this.key = key; factories++; }

        @Override public RenderLayer create(GuiVM owner, DataObject data) {
            var probe = data.get("probe").orElseThrow().toJava(GuiProbe.class);
            if (probe.vm == null) {
                probe.vm = owner;
                probe.initial = data;
            }
            check(owner == probe.vm && data == probe.initial, "同一界面的工厂收到不同初始化上下文");
            expect(IllegalStateException.class, () -> owner.operate(probe.operation));
            layers++;
            probe.events.add("create " + key);
            return probe.new Layer(key);
        }
    }

    private final class Layer implements RenderLayer, AutoCloseable {
        private final String key;
        private int passes;
        private MailFrame mail;

        Layer(String key) { this.key = key; }

        @Override public void receiveMail(MailFrame frame) {
            events.add("mail " + key);
            mail = frame;
            if (key.equals("base")) {
                if (draws == 0) sender = mail.getSender();
                check(mail.peek("async").isEmpty(), "发送层收到了自己的异步消息");
                if (draws > 0) {
                    check(value(mail.take("round").orElseThrow()).equals(top), "同键消息跨界面或过期顺序错误");
                }
                check(mail.peek("round").isEmpty(), "未消费消息返回发送层或跨界面泄漏");
                mail.send("round", message("expire"));
                mail.send("up", message("one"));
            }
            if (key.equals(top)) {
                if (draws == 1) {
                    check(value(mail.take("async").orElseThrow()).equals(top), "Lua 邮件发给了另一个界面");
                    check(value(mail.take("async").orElseThrow()).equals("original"), "异步消息未保存发送时的数据");
                }
                check(mail.take("async").isEmpty(), "异步消息重复或错误投递");
                check(value(mail.peek("up").orElseThrow()).equals("one"), "查看消息失败");
                check(value(mail.take("up").orElseThrow()).equals("one"), "查看时消费了消息");
                check(value(mail.take("up").orElseThrow()).equals("two"), "绘制期间发出的消息未按序送达");
                check(mail.take("up").isEmpty(), "重复消费");
                mail.send("round", message(top));
            }
        }

        @Override public void render(RenderFrame input) {
            check(input == frame && passes++ == draws, "帧对象被替换或层实例未复用");
            events.add("render " + key);
            if (key.equals("base")) mail.send("up", message("two"));
            int offset = key.equals("base") ? 0 : key.equals(middle) ? 4 : 8;
            int x = top.equals("right") ? 10 : 60;
            input.getGuiGraphics().fill(x + offset, 10 + offset, x + 40, 50, 0xff447799 + offset * 0x0a0300);
        }

        @Override public void operate(OperationFrame input) {
            check(input == operation, "操作帧被替换");
            events.add("operate " + key);
        }

        @Override public void close() { events.add("close " + key); }
    }

    void build(GuiRegistry registry) {
        var input = message("start").withLocal("probe", this);
        var result = registry.create(List.of(middle, "base", top), input);
        input.put("value", "changed");
        check(result == vm && "start".equals(value(initial)), "工厂持有的界面或初值错误");
        check(events.equals(List.of("create base", "create " + middle, "create " + top)), "构造顺序错误 " + events);
    }

    void draw(RenderFrame input) {
        frame = input;
        events.clear();
        vm.render(input);
        vm.operate(operation);
        check(events.equals(List.of("mail base", "render base", "mail " + middle, "render " + middle,
                "mail " + top, "render " + top, "operate " + top)), "帧分发顺序错误 " + events);
        draws++;
    }

    static CompletableFuture<Void> sendFromLua(GuiProbe first, GuiProbe second) {
        return CompletableFuture.runAsync(() -> {
            try {
                var directory = Files.createDirectories(Path.of("config/command_system/gui-mail"));
                Files.writeString(directory.resolve("root.lua"), """
                        import child.lua as child
                        function send(name)
                            assert(select('#', child.send(name)) == 0)
                            assert(not pcall(mail.send, "async"))
                            assert(not pcall(mail.send, "", {}))
                            assert(not pcall(mail.send, "async", 77))
                        end
                        """);
                Files.writeString(directory.resolve("child.lua"),
                        "function send(name) return mail.send('async', {value = name}) end");
            } catch (IOException error) {
                throw new UncheckedIOException(error);
            }
            var a = first.invoke();
            var b = second.invoke();
            CompletableFuture.allOf(a, b).orTimeout(10, TimeUnit.SECONDS).join();
            first.sendCopy();
            second.sendCopy();
        }, Thread::startVirtualThread);
    }

    private CompletableFuture<List<ValueContainer>> invoke() {
        var request = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("path", "gui-mail/root.lua"));
        var handle = ClientManager.getInstance().call("lua_instance", request);
        var reply = handle.get("read", null).toCompletableFuture().orTimeout(10, TimeUnit.SECONDS).join();
        var ref = reply.get("ref").orElseThrow().toJava(luaRef.class);
        var functions = reply.get("functions").orElseThrow().toJava(LuaPrivateFunctionTable.class);
        functions.put("mail.send", sender);
        return ref.call("send", List.of(message(top).get("value").orElseThrow())).toCompletableFuture();
    }

    private static List<ValueContainer> payload(DataObject data) {
        return List.of(message("async").get("value").orElseThrow(),
                new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("body", data)).get("body").orElseThrow());
    }

    private void sendCopy() {
        var data = message("original");
        var result = sender.function(payload(data)).toCompletableFuture().orTimeout(5, TimeUnit.SECONDS).join();
        check(result.isEmpty(), "邮箱发送函数应交付零个返回值");
        data.put("value", "changed");
    }

    void checkClosed() throws Exception {
        events.clear();
        ((AutoCloseable) vm).close();
        ((AutoCloseable) vm).close();
        check(events.equals(List.of("close " + top, "close " + middle, "close base")), "关闭时未逆序释放或重复释放");
        check(sender.function(payload(message("late"))).toCompletableFuture().isCompletedExceptionally(),
                "界面关闭后仍能投递");
    }

    static final class Broken implements RenderLayer.Factory {
        @Override public RenderLayer create(GuiVM owner, DataObject data) { return null; }
    }

    static void checkRetry(GuiRegistry registry) {
        check(attempts == 0, "创建其他界面时提前加载未选中的工厂");
        var failure = expect(IllegalStateException.class,
                () -> registry.create(List.of("retry"), message("start")));
        check(failure.getMessage().contains("retry") && "first attempt".equals(failure.getCause().getMessage()),
                "未保留工厂构造失败的原因");
        new GuiProbe("retry", "right").build(registry);
        new GuiProbe("retry", "right").build(registry);
        check(attempts == 2, "工厂构造失败后没有重试或重试成功后未复用");
    }

    static void checkRollback(GuiRegistry registry) {
        var probe = new GuiProbe("left", "right");
        registry.registerFactory("broken", 1, Broken.class);
        var input = message("init").withLocal("probe", probe);
        var failure = expect(IllegalStateException.class,
                () -> registry.create(List.of("broken", "left", "base"), input));
        check(failure.getMessage().contains("broken") && failure.getCause() != null, "未保留失败层和原因");
        check(probe.events.equals(List.of("create base", "create left", "close left", "close base")),
                "失败时未逆序回滚 " + probe.events);
        expect(IllegalStateException.class, () -> probe.vm.operate(probe.operation));
    }
}
