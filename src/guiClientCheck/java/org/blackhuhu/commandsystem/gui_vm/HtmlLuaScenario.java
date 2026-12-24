package org.blackhuhu.commandsystem.gui_vm;

import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.gui_vm.OperationFrame;
import org.blackhuhu.commandsystem.api.subsystem.html.lua.LuaEmbedding;
import org.blackhuhu.commandsystem.api.subsystem.html.render.VirtualNode;
import org.blackhuhu.commandsystem.api.subsystem.lua.RegisterLuaFunction;
import org.blackhuhu.commandsystem.api.subsystem.lua.RegisterLuaHost;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.GuiRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlRef;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.html.HtmlRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;

import static org.blackhuhu.commandsystem.gui_vm.GuiProbe.check;

/** 在真实渲染帧中只观察发布视图和已绑定的操作，通过测试宿主计数，避免直接读取 Lua 存储。 */
final class HtmlLuaScenario {
    private static final Path DIR = Path.of("config/command_system/html-lua");
    private static final AtomicInteger calls = new AtomicInteger();
    private static final AtomicInteger branches = new AtomicInteger();
    private static final CompletableFuture<List<ValueContainer>> gate = new CompletableFuture<>();
    private static final CompletableFuture<List<ValueContainer>> refresh = new CompletableFuture<>();
    private static final CompletableFuture<List<ValueContainer>> discarded = new CompletableFuture<>();
    private static volatile boolean hasPendingStyle;
    private static volatile List<ValueContainer> suspended;
    private static volatile boolean waiting;
    private static final String MAIN = """
            <import path="part/chip.html" as="chip"/>
            <import path="theme.css"/>
            <import path="other.lua" as="other"/>
            <lua>
              count = 2
              a, b, chooseA = 10, 20, true
              local offset = 5
              local index = 21
              local style = { inner = { value = 23 } }
              function added() return meter.read(count + offset) end
              function selected() return meter.branch(chooseA and a or b) end
              function externalValue(data)
                if data.external == 77 then meter.defer() count = 999 end
                return data.external + 1
              end
              return { exported = function() return count end }
            </lua>
            <template>
              <div>
                <probe id="source" label="tap" tone:="count" probe.press:="count = count + data.delta"
                       Value:="return count, nil, data.delta" Mail:="mail.send('notice', data)"
                       Pause:="meter.hold()" literal="ignored"/>
                <probe label="expr" tone:="added()"/>
                <probe label="fallback" tone:="external"/>
                <chip id="left"><probe label="slot" tone:="count"/></chip>
                <chip id="right"/>
                <probe label="choice" tone:="selected()" A:="a = data.value" B:="b = data.value"
                       flip:="chooseA = not chooseA"/>
                <probe label="module" tone:="other.read()" change:="other.set(data.value)"/>
                <probe label="nested" tone:="settings.count"/>
                <probe label="local" tone:="index" change:="index = index + data.value"/>
                <probe label="table" tone:="style.inner.value" change:="style.inner.value = data.value"/>
                <probe label="input" tone:="externalValue(data)"/>
              </div>
            </template>
            """;

    @Version("1") @RegisterLuaHost(value = "meter", side = Side.CLIENT)
    static final class Meter {
        @RegisterLuaFunction public CompletionStage<List<ValueContainer>> read(List<ValueContainer> args) {
            calls.incrementAndGet();
            return CompletableFuture.completedStage(args);
        }
        @RegisterLuaFunction public CompletionStage<List<ValueContainer>> hold(List<ValueContainer> args) {
            waiting = true;
            return gate;
        }
        @RegisterLuaFunction public CompletionStage<List<ValueContainer>> defer(List<ValueContainer> args) {
            hasPendingStyle = true;
            return discarded;
        }
        @RegisterLuaFunction public CompletionStage<List<ValueContainer>> branch(List<ValueContainer> args) {
            branches.incrementAndGet();
            if (args.getFirst().toJava(Long.class) != 30) return CompletableFuture.completedStage(args);
            suspended = args;
            return refresh;
        }
    }

    private record Input(String getKey, DataObject getData) implements OperationFrame {}
    private static org.blackhuhu.commandsystem.util.data_object.DataObject data(Map<String, ?> input) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(input);
    }

    private final GuiVM gui;
    private final HtmlRef page;
    private int step, stable, idle, reads, frames, observed;
    private LuaEmbedding previous;
    private CompletableFuture<List<ValueContainer>> result;
    private HtmlRef.View first;

    HtmlLuaScenario(GuiRegistry registry) throws IOException {
        Files.createDirectories(DIR.resolve("part"));
        Files.writeString(DIR.resolve("main.html"), MAIN);
        Files.writeString(DIR.resolve("theme.css"), "#source { span: 74 }");
        Files.writeString(DIR.resolve("other.lua"), """
                count = 17
                function read() return count end
                function set(n) count = n end
                """);
        Files.writeString(DIR.resolve("part/chip.html"), """
                <lua>count = 11</lua>
                <template><probe label="child" tone:="count" bump:="count = count + 1"/><slot/></template>
                """);
        var opts = data(Map.of("path", "html-lua/main.html", "data",
                data(Map.of("external", 8, "settings", data(Map.of("count", 19))))));
        gui = registry.create(List.of("html"), data(Map.of("html", opts)));
        page = HtmlRegistryImpl.getInstance().getRef(gui).orElseThrow();
    }

    boolean done() { return step == 25; }
    String status() { return "HTML Lua: step " + step + ", frames " + frames + ", clean frames " + idle
            + ", expression reads " + calls + ", branch reads " + branches + ", lastError " + page.getLastError(); }

    private void send(VirtualNode node, String name, int number) {
        result = node.getOperations().get(name).call(data(Map.of("value", number))).toCompletableFuture();
        stable = 0;
    }

    private boolean settled() {
        if (!result.isDone()) return false;
        result.join();
        return ++stable >= 5;
    }
    private static int tone(VirtualNode node) { return node.get("tone", Integer.class).orElseThrow(); }

    void draw(RenderFrame frame) throws Exception {
        frames++;
        gui.render(frame);
        if (step == 24) {
            if (!result.isDone()) return;
            check(result.isCompletedExceptionally() && page.isClosed(), "页面关闭后挂起的调用未取消");
            check(previous.call(data(Map.of())).toCompletableFuture().isCompletedExceptionally(), "已关闭页面仍可调用");
            gate.complete(List.of());
            step++;
            return;
        }
        if ((step < 7 || step > 9) && page.getLastError().isPresent())
            throw new AssertionError(status(), page.getLastError().orElseThrow());
        if (page.getView().isEmpty()) return;
        var view = page.getView().orElseThrow();
        var items = view.getRoots().getFirst().children();
        var root = items.getFirst();
        var left = items.get(3).children().getFirst();
        var slot = items.get(3).children().getLast().children().getFirst();
        var right = items.get(4).children().getFirst();
        var choice = items.get(5);
        var module = items.get(6);
        switch (step) {
            case 0 -> {
                check(root.getOperations().keySet().equals(Set.of("probe.press", "Value", "Pause", "Mail"))
                        && !root.triggerOperation(new Input("value", null)), "操作键分类或大小写错误");
                check(tone(root) == 2 && tone(items.get(1)) == 7 && tone(items.get(2)) == 8
                        && tone(left) == 11 && tone(right) == 11 && tone(slot) == 2, "首版 CSS 或插槽作用域不正确");
                check(tone(choice) == 10 && tone(module) == 17 && tone(items.get(7)) == 19, "条件、别名或嵌套初值错误");
                check(tone(items.get(8)) == 21 && tone(items.get(9)) == 23 && tone(items.get(10)) == 9,
                        "共享变量或外部表达式初值错误");
                first = view;
                reads = calls.get();
                check(reads == 1, "表达式未按实例执行一次");
                previous = root.getOperations().get("Value");
            }
            case 1 -> {
                check(calls.get() == reads, "干净绘制帧重复调用 Lua");
                if (++idle < 12) return;
                gui.operate(new Input("probe.press", data(Map.of("x", 2, "y", 1, "delta", 2))));
            }
            case 2 -> {
                if (tone(root) != 4 || tone(items.get(1)) != 9 || tone(slot) != 4) return;
                check(root.get("count").isEmpty() && tone(first.getRoots().getFirst().children().getFirst()) == 2,
                        "操作泄漏给组件，或旧快照被修改");
                var input = data(Map.of("delta", 32));
                result = previous.call(input).toCompletableFuture();
                input.put("delta", 99);
            }
            case 3 -> {
                if (!result.isDone()) return;
                var values = result.join();
                check(values.size() == 3 && values.getFirst().toJava(Long.class) == 4 && values.get(1).current().isNull()
                        && values.getLast().toJava(Long.class) == 32, "嵌入参数没有快照或返回值错位");
                check(left.triggerOperation(new Input("bump", null)), "导入页的操作未触发");
            }
            case 4 -> {
                if (tone(left) != 12) return;
                check(tone(right) == 11 && tone(slot) == 4, "同一文件两次展开共用私有数据");
                result = root.getOperations().get("Mail").call(data(Map.of("ok", "yes"))).toCompletableFuture();
            }
            case 5 -> {
                if (!result.isDone()) return;
                check(result.join().isEmpty(), "嵌入未取得本层的私有发送函数");
                if (++stable < 5) return;
                reads = calls.get();
                check(reads == 2 && branches.get() == 1, "只读调用、邮件或其他变量唤醒了无关表达式");
                Files.writeString(DIR.resolve("theme.css"), "#source { span: 60 }");
            }
            case 6 -> {
                if (root.getArea().w() != 60) return;
                check(tone(root) == 4 && tone(left) == 12 && previous == root.getOperations().get("Value")
                        && calls.get() == reads, "只修改 CSS 后重建了 Ref 或重新调用了干净表达式");
                Files.writeString(DIR.resolve("main.html"), MAIN.replace("count = 2", "count = ???"));
            }
            case 7 -> {
                if (page.getLastError().isEmpty()) return;
                check(page.getLastError().orElseThrow().getMessage().contains("LUA_COMPILE_ERROR"), "错误类型丢失");
                result = previous.call(data(Map.of("delta", 10))).toCompletableFuture();
            }
            case 8 -> {
                if (!result.isDone()) return;
                check(result.join().getFirst().toJava(Long.class) == 4, "失败候选抢走了旧画面的事件");
                Files.writeString(DIR.resolve("main.html"), MAIN.replace("offset = 5", "offset = 6"));
            }
            case 9 -> {
                if (page.getLastError().isPresent() || tone(items.get(1)) != 10) return;
                check(tone(root) == 4 && tone(left) == 12, "脚本更新后丢失兼容私有字段");
                check(previous.call(data(Map.of())).toCompletableFuture().isCompletedExceptionally(), "旧入口转交给新脚本");
                observed = branches.get();
                send(choice, "B", 22);
            }
            case 10 -> {
                if (!settled()) return;
                check(tone(choice) == 10 && branches.get() == observed, "未读取的字段触发重算");
                send(choice, "flip", 0);
            }
            case 11 -> {
                if (tone(choice) != 22) return;
                check(branches.get() == observed + 1, "条件分支没有按需切换");
                send(choice, "A", 14);
            }
            case 12 -> {
                if (!settled()) return;
                check(tone(choice) == 22 && branches.get() == observed + 1, "旧分支监听没有释放");
                send(module, "change", 28);
            }
            case 13 -> {
                if (tone(module) != 28) return;
                check(tone(root) == 4 && calls.get() == 3, "依赖页的同名字段污染根页");
                send(choice, "B", 30);
            }
            case 14 -> {
                if (suspended == null) return;
                check(tone(choice) == 22, "求值未完成时覆盖了旧样式");
                send(choice, "B", 31);
            }
            case 15 -> {
                if (!settled()) return;
                check(tone(choice) == 22, "等待期间发布了未完成的值");
                refresh.complete(suspended);
            }
            case 16 -> {
                check(tone(choice) != 30, "求值期间字段变更，仍发布了过时值");
                if (tone(choice) != 31) return;
                page.submit(data(Map.of("external", 9, "settings", data(Map.of("count", 25)))));
            }
            case 17 -> {
                if (tone(items.get(2)) != 9 || tone(items.get(7)) != 25 || tone(items.get(10)) != 10) return;
                check(tone(root) == 4 && tone(module) == 28, "外部数据覆盖了私有字段");
                send(items.get(8), "change", 5);
            }
            case 18 -> {
                if (tone(items.get(8)) != 26) return;
                send(items.get(9), "change", 43);
            }
            case 19 -> {
                if (tone(items.get(9)) != 43) return;
                check(calls.get() == 3 && branches.get() == observed + 3, "共享变量变化唤醒了无关绑定");
                page.submit(data(Map.of("external", 77, "settings", data(Map.of("count", 25)))));
            }
            case 20 -> {
                if (!hasPendingStyle) return;
                check(tone(items.get(10)) == 10, "异步 CSS 等待期间旧值被替换");
                page.submit(data(Map.of("external", 18, "settings", data(Map.of("count", 25)))));
            }
            case 21 -> {
                if (tone(items.get(10)) != 19) return;
                discarded.complete(List.of());
                stable = 0;
            }
            case 22 -> {
                if (++stable < 8) return;
                check(tone(root) == 4 && tone(items.get(10)) == 19, "过期样式恢复后写入了仍在使用的 Ref");
                previous = root.getOperations().get("Pause");
                result = previous.call(data(Map.of())).toCompletableFuture();
            }
            case 23 -> {
                if (!waiting) return;
                ((AutoCloseable) gui).close();
            }
            default -> throw new AssertionError("步骤 " + step);
        }
        step++;
    }
}
