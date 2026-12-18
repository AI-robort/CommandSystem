package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry.Code;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.backend.BackendRegistryImpl;
import org.blackhuhu.commandsystem.register_list.BackendMethodRegister;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;

import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromJava;

/** 经 FML 扫描和指令森林验证同端注入。无需在测试 JVM 中创建 Minecraft 客户端。 */
public final class GuiCommandCheck {
    private static final DataCodecRegistry CODEC = DataObjectTypeRegister.builtins().create();
    private static final CompletableFuture<Void> resume = new CompletableFuture<>();
    private static int calls;

    private static final class Context implements RenderContext, Command.Watch {
        private final BackendRegistryImpl backend;
        private final int id;
        private volatile boolean open = true;

        Context(BackendRegistryImpl backend, int id) { this.backend = backend; this.id = id; }
        @Override public int guiVmId() { return id; }
        @Override public boolean isOpen() { return open; }
        @Override public boolean hasLayer(String key) { return open && "popup".equals(key); }
        @Override public CompletionStage<DataObject> execute(String input) { return backend.executeFromGui(this, input); }
        @Override public CompletionStage<DataObject> execute(String input, DirtyMarkTransfer dirty) {
            return backend.executeFromGui(this, input, dirty);
        }
    }

    private abstract static class Probe implements Module {
        @Override public void init(DataObject data) {}
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
        @Override public void saveOnRelease() {}
        @Override public boolean release(String key) { return false; }
    }

    @Version("1") @BackendMethod(key = "common", side = Side.COMMON)
    private static final class Shared extends Probe {
        @Command(template = "popup show <guiVmId:long>", side = Side.CLIENT)
        private DataObject show(RenderContext context, DataObject args) {
            check(context.hasLayer("popup"), "来源上下文已经失效");
            calls++;
            return args.with("actual", fromJava(CODEC, context.guiVmId()));
        }

        @Command(template = "server", side = Side.SERVER)
        private DataObject server(DataObject args) { return args; }
    }

    @Version("1") @BackendMethod(key = "page", side = Side.CLIENT)
    private static final class Page extends Probe {
        static final CompletableFuture<DataObject> pending = new CompletableFuture<>();
        static DirtyMarkTransfer mark;

        @Command(template = "page query", side = Side.CLIENT)
        private CompletionStage<DataObject> query(RenderContext context, DataObject args, DirtyMarkTransfer dirty) {
            mark = dirty;
            return pending.thenApply(ignored -> args.with("actual", fromJava(CODEC, context.guiVmId())));
        }

        @Command(template = "page later", side = Side.CLIENT)
        private CompletionStage<DataObject> later(RenderContext context, DataObject args) {
            return resume.thenCompose(ignored -> context.execute("popup show 42"));
        }

        @Command(template = "page plain", side = Side.CLIENT)
        private DataObject plain(DataObject args) { return args; }
    }

    @Version("1") @BackendMethod(key = "bad", side = Side.SERVER)
    private static final class ClientToServer extends Probe {
        @Command(template = "bad", side = Side.CLIENT)
        DataObject bad(RenderContext context, DataObject args) { return args; }
    }

    @Version("1") @BackendMethod(key = "bad", side = Side.CLIENT)
    private static final class ServerToClient extends Probe {
        @Command(template = "bad", side = Side.SERVER)
        DataObject bad(RenderContext context, DataObject args) { return args; }
    }

    @Version("1") @BackendMethod(key = "bad", side = Side.CLIENT)
    private static final class ClientWithAccount extends Probe {
        @Command(template = "bad", side = Side.CLIENT)
        DataObject bad(ServerDatabaseRegistry account, DataObject args) { return args; }
    }

    public static void main(String[] args) throws Exception {
        var client = registry(Side.CLIENT, Shared.class, Page.class);
        var server = registry(Side.SERVER, Shared.class, Page.class);
        var a = new Context(client, 1);
        var b = new Context(client, 2);
        reply(client.execute("popup show 1"), Code.FORBIDDEN);
        reply(client.executeFromGui(null, "popup show 1"), Code.FORBIDDEN);
        check(!client.release("common"), "缺少上下文时不能加载接收模块");
        reply(server.executeFromGui(a, "server"), Code.FORBIDDEN);
        reply(server.execute("server"), Code.SUCCESS);
        reply(server.execute("popup show 1"), Code.UNKNOWN_COMMAND);
        reply(a.execute("server"), Code.UNKNOWN_COMMAND);
        reply(a.execute("popup show text"), Code.INVALID_ARGUMENT);
        var first = reply(a.execute("popup show 2"), Code.SUCCESS).get("data").orElseThrow().toJava(DataObject.class);
        check(first.get("actual").orElseThrow().toJava(Long.class) == 1 && first.get("guiVmId").orElseThrow().toJava(Long.class) == 2, "业务参数覆盖了来源界面");
        check(reply(b.execute("page plain"), Code.SUCCESS).get("data").orElseThrow().toJava(DataObject.class).values().isEmpty(),
                "普通指令的业务参数中混入了上下文");
        reply(client.execute("page plain"), Code.SUCCESS);

        var dirty = new DirtyMarkTransfer();
        reply(client.execute("page query", new DirtyMarkTransfer()), Code.FORBIDDEN);
        var query = a.execute("page query", dirty);
        var originalMark = Page.mark;
        originalMark.markDirty();
        check(!dirty.isDirty(), "查询成功前不能转发通知");
        reply(b.execute("page query", dirty), Code.FORBIDDEN);
        var old = a.execute("page later");
        var current = b.execute("page later");
        a.open = false;
        reply(a.execute("page plain"), Code.UNAVAILABLE);
        var replacement = new Context(client, a.id);
        Page.pending.complete(null);
        reply(query, Code.UNAVAILABLE);
        originalMark.markDirty();
        check(!dirty.isDirty() && !client.watching(dirty), "关闭后仍交付原界面的查询结果或通知");
        reply(replacement.execute("page query", dirty), Code.COMMAND_DISABLED);
        var other = new DirtyMarkTransfer();
        check(reply(b.execute("page query", other), Code.SUCCESS).get("data").orElseThrow().toJava(DataObject.class).get("actual").orElseThrow().toJava(Long.class) == b.id,
                "监听没有使用原界面身份");
        Page.mark.markDirty();
        check(other.markClean() && client.watching(other), "其他界面的监听被误清理");
        reply(replacement.execute("popup show 2"), Code.SUCCESS);
        CompletableFuture.runAsync(() -> resume.complete(null)).get(5, TimeUnit.SECONDS);
        check(reply(old, Code.SUCCESS).get("data").orElseThrow().toJava(DataObject.class).get("code").orElseThrow().toJava(String.class).equals("UNAVAILABLE"), "旧回调误投到复用编号的界面");
        var nested = reply(current, Code.SUCCESS).get("data").orElseThrow().toJava(DataObject.class);
        check(nested.get("data").orElseThrow().toJava(DataObject.class).get("actual").orElseThrow().toJava(Long.class) == 2 && calls == 3,
                "异步续调丢失来源或执行次数异常");
        reply(client.execute("popup show 1"), Code.FORBIDDEN);
        invalid(Side.CLIENT, ServerToClient.class);
        invalid(Side.SERVER, ClientToServer.class);
        invalid(Side.CLIENT, ClientWithAccount.class);
        System.out.println("GuiCommandCheck passed");
    }

    private static BackendRegistryImpl registry(Side side, Class<?>... types) throws Exception {
        var bridge = new BackendMethodRegister();
        AutoRegistry.scan(VersionRegistrationCheck.read(types), Dist.CLIENT, "test",
                Map.of(BackendMethod.class.getName(), bridge));
        bridge.scanCommands(Command.class, Dist.CLIENT);
        var backend = new BackendRegistryImpl(side, CODEC, () -> side,
                () -> { throw new AssertionError("不应请求服务端账号"); });
        bridge.install(side, backend);
        backend.init(new org.blackhuhu.commandsystem.util.data_object.DataObject());
        return backend;
    }

    private static void invalid(Side side, Class<?> type) throws Exception {
        try {
            registry(side, type);
            throw new AssertionError("接受了错误的注入声明 " + type);
        } catch (IllegalArgumentException expected) {
            check(expected.getCause() instanceof IllegalArgumentException, "注入声明失败原因丢失");
        }
    }

    private static DataObject reply(CompletionStage<DataObject> stage, Code code) throws Exception {
        var reply = stage.toCompletableFuture().get(5, TimeUnit.SECONDS);
        check(reply.get("code").orElseThrow().toJava(String.class).equals(code.name()), "预期 " + code + "，实际 " + reply.get("code").orElseThrow().toJava(String.class));
        return reply;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
