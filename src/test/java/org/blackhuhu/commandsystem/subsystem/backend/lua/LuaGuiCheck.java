package org.blackhuhu.commandsystem.subsystem.backend.lua;

import net.minecraft.server.packs.resources.ResourceProvider;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.lua.LuaExecutor;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.auto_register.file_web.LuaFileNodeFactory;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebRuntime;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.LuaCodeLibraryImpl;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.LuaSaveCodec;
import org.blackhuhu.commandsystem.subsystem.html.file.CssFileNodeFactory;
import org.blackhuhu.commandsystem.subsystem.html.file.HtmlFileNodeFactory;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary.UpdateResult.*;
import static org.blackhuhu.commandsystem.subsystem.backend.lua.LuaRuntimeCheck.CODEC;

/** 同一代码页在两个界面中共享编译版本，但事件、业务字段和异步指令都绑定原界面。 */
final class LuaGuiCheck {
    private static final String PAGE = """
            <import>
                theme.css
                card.html as card
                tools.lua as tools
            </import>
            <style>button { color: red }</style>
            <lua>
            local n = 0
            count = 0
            function increment() n = n + 1 return n end
            function inspect() return tools.inspect() end
            function delayed() command.exec("defer") return tools.inspect() end
            function read() return count end
            </lua>
            <template><card/><button onclick="count = count + 1"/></template>
            """;

    static void run(LuaKernelImpl kernel, DatabaseRegistry database, Path root) throws Exception {
        Path dir = Files.createDirectory(root.resolve("gui"));
        Files.writeString(dir.resolve("main.html"), PAGE);
        Files.writeString(dir.resolve("card.html"), "<template/>");
        Files.writeString(dir.resolve("theme.css"), "button { width: 12 }");
        Files.writeString(dir.resolve("tools.lua"), "function inspect() return command.exec('inspect').text end");
        Files.writeString(dir.resolve("normal.lua"), """
                function inspect() return command.exec("ordinary").text end
                function pause() flow.sleep(1) end
                """);
        var mutations = new AtomicInteger();
        try (var runtime = new FileWebRuntime(dir, () -> ResourceProvider.EMPTY, suffix -> switch (suffix) {
            case "html" -> new HtmlFileNodeFactory();
            case "css" -> new CssFileNodeFactory();
            case "lua" -> new LuaFileNodeFactory();
            default -> null;
        }); var library = new LuaCodeLibraryImpl()) {
            var files = new FileWebImpl();
            files.bind(runtime);
            library.bind(kernel, database, files, CODEC, mutations::incrementAndGet);
            var a = new Context(1);
            var b = new Context(2);
            try (var first = library.instantiateGui("main.html", a);
                 var second = library.instantiateGui("main.html", b)) {
                check(first.rootInstance() == second.rootInstance(), "同页应复用编译模板");
                check(text(first.call("inspect")).equals("gui-1") && text(second.call("inspect")).equals("gui-2"),
                        "导入页发出的命令应沿用发起界面");
                var event = first.rootInstance().version().functions().stream()
                        .filter(name -> name.startsWith("__html_")).findFirst().orElseThrow();
                first.call(event).results().toCompletableFuture().get(5, TimeUnit.SECONDS);
                check(number(first.call("read")) == 1 && number(second.call("read")) == 0, "事件写入串到其他界面");
                reload(dir, files, first);
                check(mutations.get() == 0 && library.snapshot().refs().isEmpty(), "临时页面写入了存档");
                var delayed = first.call("delayed");
                suspended(kernel, delayed);
                try (var normal = library.instantiate("normal.lua")) {
                    check(text(normal.call("inspect")).equals("ordinary"), "普通脚本误用了界面上下文");
                    var paused = normal.call("pause");
                    suspended(kernel, paused);
                    check(library.pendingCalls().size() == 2, "临时事件仍须由执行器管理");
                    var saved = LuaSaveCodec.decode(LuaSaveCodec.encode(library.snapshot(), CODEC), CODEC);
                    check(saved.refs().keySet().equals(Set.of(normal.refKey())) && saved.pendingCalls().size() == 1
                            && saved.pendingCalls().getFirst().callId().equals(paused.invocation().callId()),
                            "存档必须保留普通挂起调用，排除界面和在途命令");
                    a.open = false;
                    a.reply.complete(CODEC.builder().build());
                    check(text(delayed).equals("unavailable") && a.sent.equals(List.of("inspect", "defer"))
                            && b.sent.equals(List.of("inspect")), "晚到的调用不能改投另一个界面或普通后端");
                    kernel.executor().tick();
                    paused.results().toCompletableFuture().get(5, TimeUnit.SECONDS);
                }
            }
            check(!library.busy() && files.getNode("main.html").isEmpty(), "界面关闭未归还文件入口");
            try {
                library.load("theme.css");
                throw new AssertionError("CSS 不能作为 Lua 代码页");
            } catch (IllegalArgumentException expected) {
                check(files.getNode("theme.css").isEmpty(), "错误类型没有归还入口");
            }
        }
    }

    private static void reload(Path dir, FileWeb files, LuaRef ref) throws Exception {
        var page = files.getNode("main.html").orElseThrow();
        var version = ref.rootInstance().version();
        check(number(ref.call("increment")) == 1, "首次初始化顶层 local");
        String styled = PAGE.replace("red", "blue");
        Files.writeString(dir.resolve("main.html"), styled);
        page.retryReload();
        check(ref.checkUpdate() == UNCHANGED && ref.rootInstance().version() == version, "内联样式修改触发了 Lua 重编译");
        Files.writeString(dir.resolve("theme.css"), "button { width: 18 }");
        files.getNode("theme.css").orElseThrow().retryReload();
        check(ref.checkUpdate() == UNCHANGED && ref.rootInstance().version() == version
                && number(ref.call("increment")) == 2, "外部样式修改重置了顶层 local");
        Files.writeString(dir.resolve("main.html"), styled.replace("count = 0", "syntax error !"));
        page.retryReload();
        check(ref.checkUpdate() == FAILED && ref.rootInstance().version() == version, "错误脚本替换了已发布版本");
        Files.writeString(dir.resolve("main.html"), styled.replace("count + 1", "count + 2"));
        page.retryReload();
        check(ref.checkUpdate() == UPDATED && ref.rootInstance().version() != version
                && number(ref.call("read")) == 1, "事件变化没有换版或清空了页面字段");
    }

    private static void suspended(LuaKernelImpl kernel, LuaRef.Frame frame) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (kernel.executor().state(frame) != LuaExecutor.State.SUSPENDED) {
            check(System.nanoTime() < end && !frame.results().toCompletableFuture().isDone(), "等待 Lua 挂起失败");
            Thread.sleep(1);
        }
    }

    private static String text(LuaRef.Frame frame) throws Exception {
        return CODEC.registry().toJava(frame.results().toCompletableFuture().get(5, TimeUnit.SECONDS).getFirst(), String.class);
    }

    private static long number(LuaRef.Frame frame) throws Exception {
        return CODEC.registry().toJava(frame.results().toCompletableFuture().get(5, TimeUnit.SECONDS).getFirst(), Long.class);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static final class Context implements RenderContext {
        final int id;
        final List<String> sent = new CopyOnWriteArrayList<>();
        final CompletableFuture<DataObject> reply = new CompletableFuture<>();
        volatile boolean open = true;

        Context(int id) { this.id = id; }

        @Override public int guiVmId() { return id; }
        @Override public boolean isOpen() { return open; }
        @Override public boolean hasLayer(String key) { return open && key.equals("html"); }
        @Override public CompletionStage<DataObject> execute(String input) {
            if (open) {
                sent.add(input);
                if (input.equals("defer")) return reply;
            }
            return CompletableFuture.completedFuture(CODEC.builder()
                    .put("text", open ? "gui-" + id : "unavailable").build());
        }
    }
}
