package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry.Code;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.backend.command.CommandDispatcher;
import org.blackhuhu.commandsystem.api.data.ValueContainer;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.backend.BackendBinding;
import org.blackhuhu.commandsystem.backend.BackendRegistryImpl;
import org.blackhuhu.commandsystem.backend.ServerBackend;
import org.blackhuhu.commandsystem.backend.command.CommandWatch;
import org.blackhuhu.commandsystem.database.DirtyListeners;
import org.blackhuhu.commandsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.register_list.BackendMethodRegister;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.Side;

import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.Reference;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromJava;
import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromMap;

/** 通过 FML 扫描、版本选择及真实注册桥调用后端，检查模板匹配与模块生命周期。 */
public final class BackendCommandCheck {
    private static final DataCodecRegistry CODEC = DataObjectTypeRegister.builtins().create();
    private static final AtomicInteger created = new AtomicInteger();
    private static final AtomicInteger initialized = new AtomicInteger();
    private static final CompletableFuture<DataObject> pending = new CompletableFuture<>();

    private static DataObject forward(DataObject empty, DataObject args) {
        return fromMap(CODEC, Map.of("code", "SUCCESS", "message", "", "data", args.with("forwarded", fromJava(CODEC, true))));
    }

    private static DataObject forwardQuery(DataObject empty, DirtyListeners local, DataObject args, DirtyMarkTransfer dirty) {
        local.add(dirty);
        return forward(empty, args);
    }

    private abstract static class Probe implements Module {
        DataObject initial;
        Probe() { created.incrementAndGet(); }
        @Override public void init(DataObject data) {
            initialized.incrementAndGet();
            if (data.get("reject").isPresent()) throw new IllegalStateException("拒绝初始化");
            initial = data;
        }
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
        @Override public void saveOnRelease() {}
        @Override public boolean release(String key) { return false; }
    }

    @Version("1.0")
    @BackendMethod(key = "work", side = Side.SERVER)
    private static final class Old extends Probe {
        @Command(template = "old <name>", side = Side.SERVER)
        private DataObject old(DataObject args) { throw new AssertionError("旧指令被保留"); }

        @Command(template = "unit set", side = Side.CLIENT)
        static int invalid() { throw new AssertionError("落选类不应参与二段扫描"); }
    }

    @Version("1.1")
    @BackendMethod(key = "work", side = Side.SERVER)
    private static final class Work extends Probe {
        @Command(template = "unit set [items] {options}", side = Side.SERVER)
        private DataObject set(DataObject args) {
            check(initial != null, "先初始化再执行");
            return args.with("initial", fromJava(CODEC, initial));
        }

        @Command(template = "unit set", side = Side.SERVER)
        private DataObject shortPath(DataObject args) { return args.with("short", fromJava(CODEC, true)); }

        @Command(template = "unit fixed info", side = Side.SERVER)
        private DataObject fixed(DataObject args) { return args.with("literal", fromJava(CODEC, true)); }

        @Command(template = "unit <id> info", side = Side.SERVER)
        private DataObject info(DataObject args) { return args; }

        @Command(template = "unit <name> remove", side = Side.SERVER)
        private DataObject remove(DataObject args) { return args; }

        @Command(template = "unit configure <name:string> <id:long> <enabled:boolean> <scale:double>", side = Side.SERVER)
        private DataObject configure(DataObject args) { return args; }

        @Command(template = "camera set <x:double> <y:double> <z:double>", side = Side.CLIENT)
        private DataObject position(DataObject args) { return args; }

        @Command(template = "work wait", side = Side.SERVER)
        private CompletionStage<DataObject> waitForResult(DataObject args) { return pending; }

        @Command(template = "work fail", side = Side.SERVER)
        private DataObject fail(DataObject args) { throw new IllegalArgumentException("内部故障详情"); }

        @Command(template = "work async-fail", side = Side.SERVER)
        private CompletionStage<DataObject> failLater(DataObject args) {
            return CompletableFuture.failedFuture(new IllegalStateException("内部故障详情"));
        }

        @Command(template = "work null", side = Side.SERVER)
        private DataObject missingResult(DataObject args) { return null; }

        @Command(template = "work echo <code> <message> <data>", side = Side.SERVER)
        private DataObject echo(DataObject args) { return args; }
    }

    @Version("1") @BackendMethod(key = "screen", side = Side.CLIENT)
    private static final class ClientCommands extends Probe {
        @Command(template = "open screen", side = Side.SERVER)
        private DataObject open(DataObject args) { throw new AssertionError("独立服务端执行了客户端实现"); }

        @Command(template = "local screen", side = Side.CLIENT)
        private DataObject open(DataObject args, DirtyMarkTransfer dirty) { return args; }
    }

    private static final class Replacement extends Probe {
        final CompletableFuture<DataObject> result = new CompletableFuture<>();

        private DataObject echo(DataObject args) { return args.with("initial", fromJava(CODEC, initial)); }
        private CompletionStage<DataObject> waitForResult(DataObject args) { return result; }
    }

    @Version("1") @BackendMethod(key = "query", side = Side.SERVER)
    private static final class Query extends Probe implements BackendBinding {
        final DirtyListeners changes = new DirtyListeners();
        final CompletableFuture<DataObject> deferred = new CompletableFuture<>();
        BackendRegistry backend;
        boolean fail;
        int writes;

        @Override public void bind(Side side, BackendRegistry backend) {
            check(initial != null && side == Side.SERVER, "应在模块初始化后绑定逻辑端");
            this.backend = backend;
        }

        @Command(template = "inspect <name>", side = Side.SERVER)
        private DataObject inspect(DataObject args, DirtyMarkTransfer dirty) {
            check(backend != null, "首次调用指令时尚未绑定后端");
            changes.add(dirty);
            if (fail) throw new IllegalStateException("查询失败");
            return args.with("watch", fromJava(CODEC, dirty != null));
        }

        @Command(template = "account", side = Side.SERVER)
        private DataObject account(ServerDatabaseRegistry bound, DataObject args, DirtyMarkTransfer dirty) {
            changes.add(dirty);
            return bound.account();
        }

        @Command(template = "write", side = Side.SERVER)
        private DataObject write(DataObject args) { return args.with("writes", fromJava(CODEC, ++writes)); }

        @Command(template = "deferred", side = Side.SERVER)
        private CompletionStage<DataObject> deferred(DataObject args, DirtyMarkTransfer dirty) {
            changes.add(dirty);
            return deferred;
        }
    }

    public static void main(String[] args) throws Exception {
        var register = new BackendMethodRegister();
        var rules = AutoRegistry.rules(() -> AutoRegistry.registerVersionedHandler(BackendMethod.class, register,
                Map.of(Command.class, register::scanCommands)));
        AutoRegistry.scan(VersionRegistrationCheck.read(Old.class), Dist.DEDICATED_SERVER, "base", rules);
        AutoRegistry.scan(VersionRegistrationCheck.read(Work.class), Dist.DEDICATED_SERVER, "addon", rules);
        AutoRegistry.registerMembers(rules, Dist.DEDICATED_SERVER);
        var empty = new org.blackhuhu.commandsystem.util.data_object.DataObject();
        var caller = new AtomicReference<>(Side.SERVER);
        var backend = new ServerBackend(CODEC, caller::get, () -> { throw new AssertionError("多余注入"); });
        register.install(Side.SERVER, backend);
        check(backend.has("work", Module.class) && !backend.release("work"), "登记后应能查到类型");
        var signature = MethodType.methodType(DataObject.class, DataObject.class);
        var info = MethodHandles.lookup().findVirtual(Work.class, "info", signature);
        var obsolete = MethodHandles.lookup().findVirtual(Old.class, "old", signature);
        var forward = MethodHandles.lookup().findStatic(BackendCommandCheck.class, "forward",
                signature.insertParameterTypes(0, DataObject.class)).bindTo(empty);
        backend.registerCommand("remote <key>", "remote", forward);
        backend.registerCommand("unit stale info", "missing", info);
        backend.registerCommand("unit obsolete info", "work", obsolete);
        backend.registerCommand("discard <value:long>", "work", info);
        check(backend.unregisterCommand("  discard   <value:long> "), "初始化前应能撤销登记");
        reject(backend, "unit set", Code.UNAVAILABLE);
        reject(backend, "unit set [", Code.UNAVAILABLE);
        backend.init(empty);
        var forwarded = run(backend, "remote demo");
        check(forwarded.get("forwarded").orElseThrow().toJava(Boolean.class) && forwarded.get("key").orElseThrow().toJava(String.class).equals("demo"),
                "转发入口无需本端模块实例");
        disabled(backend, "discard 1");
        disabled(backend, "discard invalid-long");
        for (String invalid : List.of("", "   ", "unit set [", "unit set []{}")) {
            reject(backend, invalid, Code.SYNTAX);
        }
        for (String unknown : List.of("old test", "unit set [1, 2]", "unit set [] {} trailing")) {
            reject(backend, unknown, Code.UNKNOWN_COMMAND);
        }
        for (String invalid : List.of("unit set [1] {\"k\":1,\"k\":2}", "unit set [1} {}", "unit set {} {}", "unit set [] []",
                "unit configure x 1.5 true 2", "unit configure x 1 yes 2", "unit configure x 1 true NaN",
                "unit configure x 9223372036854775808 true 2")) {
            reject(backend, invalid, Code.INVALID_ARGUMENT);
        }
        reject(backend, "camera set 3 4 5", Code.FORBIDDEN);
        var remoteError = backend.execute("discard 1");
        backend.registerCommand("remote failed", "remote", MethodHandles.dropArguments(
                MethodHandles.constant(CompletionStage.class, remoteError), 0, DataObject.class));
        var relayed = reject(backend, "remote failed", Code.COMMAND_DISABLED);
        check(relayed == remoteError.toCompletableFuture().join(), "转发应原样传递远端失败回执");
        var decoded = CODEC.objectCodec().decode(CODEC.objectCodec().encode(relayed, CODEC), CODEC);
        check(decoded.get("code").orElseThrow().toJava(String.class).equals("COMMAND_DISABLED") && decoded.get("data").orElseThrow().current().isNull(),
                "错误码和显式空值在传输后保留");
        var invalidReply = relayed.with("data", fromJava(CODEC, empty.with("private", fromJava(CODEC, true))));
        backend.registerCommand("remote invalid", "remote", MethodHandles.dropArguments(
                MethodHandles.constant(DataObject.class, invalidReply), 0, DataObject.class));
        reject(backend, "remote invalid", Code.EXECUTION_FAILED);

        var brokenContext = new ServerBackend(CODEC, () -> {
            throw new IllegalStateException("内部上下文详情");
        }, () -> { throw new AssertionError("多余注入"); });
        register.install(Side.SERVER, brokenContext);
        brokenContext.init(empty);
        var internal = reject(brokenContext, "unit set", Code.INTERNAL);
        check(internal.get("message").orElseThrow().toJava(String.class).equals("指令系统内部错误"), "内部故障只公开通用消息");
        check(created.get() == 0 && initialized.get() == 0, "失败的匹配、参数绑定和调用端检查须在构造前完成");

        var first = run(backend, "unit set [1, \"two words\", null] {\"path\":[1, 2], \"meta\":{\"name\":\"a } b\", \"ok\":true}}");
        check(first.get("initial").orElseThrow().toJava(DataObject.class).values().isEmpty(), "无显式初始化时使用空快照");
        List<?> items = first.get("items").orElseThrow().toJava(List.class);
        check(((ValueContainer) items.get(0)).toJava(Long.class) == 1L
                && ((ValueContainer) items.get(1)).toJava(String.class).equals("two words")
                && ((ValueContainer) items.get(2)).current().isNull(), "混合列表的类型和顺序");
        var options = first.get("options").orElseThrow().toJava(DataObject.class);
        var meta = options.get("meta").orElseThrow().toJava(DataObject.class);
        check(options.get("path").orElseThrow().toJava(List.class).size() == 2
                && meta.get("name").orElseThrow().toJava(String.class).equals("a } b")
                && meta.get("ok").orElseThrow().toJava(Boolean.class), "映射、子映射和嵌套列表");
        check(created.get() == 1 && initialized.get() == 1, "首次指令应直接完成构造和初始化");
        var response = reply(backend.execute("work echo FORBIDDEN hello 42"), Code.SUCCESS);
        var echo = CODEC.objectCodec().decode(CODEC.objectCodec().encode(response, CODEC), CODEC).get("data").orElseThrow().toJava(DataObject.class);
        check(echo.get("code").orElseThrow().toJava(String.class).equals("FORBIDDEN") && echo.get("message").orElseThrow().toJava(String.class).equals("hello")
                && echo.get("data").orElseThrow().toJava(String.class).equals("42"), "业务字段与回执字段同名时仍是成功结果");
        for (String input : List.of("work fail", "work async-fail", "work null")) {
            var failure = reject(backend, input, Code.EXECUTION_FAILED);
            check(failure.get("message").orElseThrow().toJava(String.class).equals("指令执行失败"), "同步和异步错误都不应暴露内部详情");
        }

        var typed = run(backend, "unit configure \"two words\" 9007199254740993 true -2.5");
        check(typed.get("name").orElseThrow().toJava(String.class).equals("two words") && typed.get("id").orElseThrow().toJava(Long.class) == 9007199254740993L
                && typed.get("enabled").orElseThrow().toJava(Boolean.class) && typed.get("scale").orElseThrow().toJava(Double.class) == -2.5, "具名参数按声明类型绑定");
        check(run(backend, "unit set").get("short").orElseThrow().toJava(Boolean.class), "前缀本身可执行");
        check(run(backend, "unit fixed info").get("literal").orElseThrow().toJava(Boolean.class), "固定词优先");
        check(run(backend, "unit fixed remove").get("name").orElseThrow().toJava(String.class).equals("fixed"), "固定词失败回退");
        check(run(backend, "unit 42 info").get("id").orElseThrow().toJava(String.class).equals("42"), "共享路径的参数名按终点绑定");
        check(run(backend, "unit stale info").get("id").orElseThrow().toJava(String.class).equals("stale"), "缺少模块的固定路径不能遮挡有效参数分支");
        check(run(backend, "unit obsolete info").get("id").orElseThrow().toJava(String.class).equals("obsolete"), "旧类的方法不能挂到新类的句柄上");
        caller.set(Side.CLIENT);
        check(run(backend, "camera set 3 4 5").get("y").orElseThrow().toJava(Double.class) == 4, "不同根词与来源端");
        caller.set(Side.SERVER);
        check(created.get() == 1 && initialized.get() == 1, "同模块的所有指令共享一个实例");

        checkRegistrations(backend, info);
        try {
            backend.init(empty.with("reject", fromJava(CODEC, true)));
            throw new AssertionError("在线刷新失败应报告给上级");
        } catch (IllegalStateException expected) {
            check(run(backend, "unit 42 info").get("newId").orElseThrow().toJava(Long.class) == 42, "刷新失败不应回退已替换的入口");
            check(run(backend, "unit fixed info").get("literal").orElseThrow().toJava(Boolean.class), "刷新失败应继续使用原有的指令森林");
        }
        var waiting = backend.execute("work wait");
        check(backend.unregisterCommand("work wait"), "允许注销在途指令");
        disabled(backend, "work wait");
        check(!backend.release("work"), "在途指令占用模块");
        pending.complete(empty);
        check(success(waiting) == empty && backend.release("work"), "异步结束后可释放");
        backend.init(empty.with("reject", fromJava(CODEC, true)));
        reject(backend, "unit set [] {}", Code.UNAVAILABLE);
        backend.init(empty.with("round", fromJava(CODEC, 2)));
        var restored = run(backend, "unit set [] {}");
        check(restored.get("initial").orElseThrow().toJava(DataObject.class).get("round").orElseThrow().toJava(Long.class) == 2
                && created.get() == 3 && initialized.get() == 4,
                "释放后按新快照重建，初始化失败后可重试");
        check(run(backend, "unit 42 info").get("newId").orElseThrow().toJava(Long.class) == 42, "刷新后保留重新登记的参数名和类型");
        disabled(backend, "unit set");
        disabled(backend, "work wait");
        disabled(backend, "discard 1");
        checkModuleKeys(backend, info);
        checkReplacement(backend, info, forward, empty);
        checkWatches();
        checkServerDispatcher(backend);
        checkRemoteDeclarations();
        System.out.println("BackendCommandCheck passed");
    }

    private static void checkRemoteDeclarations() throws Exception {
        var bridge = new BackendMethodRegister();
        var rules = AutoRegistry.rules(() -> AutoRegistry.registerVersionedHandler(BackendMethod.class, bridge,
                Map.of(Command.class, bridge::scanCommands)));
        AutoRegistry.scan(VersionRegistrationCheck.read(ClientCommands.class), Dist.DEDICATED_SERVER, "example", rules);
        var loader = Thread.currentThread().getContextClassLoader();
        var reads = new AtomicInteger();
        var name = ClientCommands.class.getName();
        var resource = name.replace('.', '/') + ".class";
        Thread.currentThread().setContextClassLoader(new ClassLoader(loader) {
            @Override protected Class<?> loadClass(String requested, boolean resolve) throws ClassNotFoundException {
                if (requested.equals(name)) throw new AssertionError("服务端尝试加载客户端业务类");
                return super.loadClass(requested, resolve);
            }
            @Override public InputStream getResourceAsStream(String path) {
                if (resource.equals(path)) reads.incrementAndGet();
                return super.getResourceAsStream(path);
            }
        });
        try {
            AutoRegistry.registerMembers(rules, Dist.DEDICATED_SERVER);
            check(reads.get() == 1, "未在第二阶段索引对端声明");
            for (int i = 0; i < 2; i++) {
                var server = new ServerBackend(CODEC, () -> Side.SERVER, () -> null);
                bridge.install(Side.SERVER, server);
                server.init(new org.blackhuhu.commandsystem.util.data_object.DataObject());
                reject(server, "local screen", Code.UNKNOWN_COMMAND);
                // 转发桩已登记，但没有真实玩家连接，不可投递。
                reject(server, "open screen", Code.FORBIDDEN);
                server.saveOnRelease();
            }
            check(reads.get() == 1, "装配新的运行时不应重新扫描对端方法");
        } finally {
            Thread.currentThread().setContextClassLoader(loader);
        }
    }

    private static void checkServerDispatcher(ServerBackend backend) {
        var other = new ServerBackend(CODEC, () -> Side.SERVER, () -> { throw new AssertionError("多余注入"); });
        other.init(new org.blackhuhu.commandsystem.util.data_object.DataObject());
        var dispatcher = backend.dispatcher();
        check(dispatcher == backend.dispatcher() && dispatcher != other.dispatcher(), "分发器必须按服务端隔离");
        var foreign = dispatcher.execute(other.system(), "remote demo", null);
        check(foreign.toCompletableFuture().isDone(), "其他服务端签发的来源不能入队");
        reply(foreign, Code.FORBIDDEN);

        var request = dispatcher.execute(backend.system(), "remote demo", null);
        var abandoned = other.dispatcher().execute(other.system(), "unused", null);
        check(!request.toCompletableFuture().isDone() && !abandoned.toCompletableFuture().isDone(), "请求应等待本服调度");
        other.saveOnRelease();
        check(other.dispatcher().state() == CommandDispatcher.State.CLOSED
                && other.termination().toCompletableFuture().isDone(), "后端释放后应结束本服分发");
        check(abandoned.toCompletableFuture().isDone(), "关闭时必须结束排队请求");
        reply(abandoned, Code.UNAVAILABLE);
        check(dispatcher.state() == CommandDispatcher.State.OPEN && !request.toCompletableFuture().isDone(),
                "关闭其他服务端干扰了本服请求");
        backend.tick();
        check(request.toCompletableFuture().isDone() && success(request).get("forwarded").orElseThrow().toJava(Boolean.class), "本服队列未正常执行");
        backend.saveOnRelease();
    }

    private static void checkWatches() throws Exception {
        var register = new BackendMethodRegister();
        AutoRegistry.scan(VersionRegistrationCheck.read(Query.class), Dist.CLIENT,
                "example", Map.of(BackendMethod.class.getName(), register));
        register.scanCommands(Command.class, Dist.CLIENT);
        var empty = new org.blackhuhu.commandsystem.util.data_object.DataObject();
        try (var server = new ServerDatabaseRegistryImpl()) {
            UUID player = UUID.randomUUID(), first = UUID.randomUUID(), second = UUID.randomUUID();
            var account = empty.with("playerId", fromJava(CODEC, player)).with("accountId", fromJava(CODEC, first));
            server.putAccount(first, account);
            server.putAccount(second, account.with("accountId", fromJava(CODEC, second)));
            var backend = new ServerBackend(CODEC, () -> Side.SERVER, () -> server.forPlayer(player));
            register.install(Side.SERVER, backend);
            backend.init(empty);
            var watch = (CommandWatch) backend;
            check(!run(backend, "inspect test").get("watch").orElseThrow().toJava(Boolean.class), "普通查询不应创建监听");
            var query = (Query) backend.get("query", Module.class).orElseThrow();
            check(query.backend == backend, "绑定了错误的后端");
            var plain = new DirtyMarkTransfer();
            check(success(watch.execute("write", plain)).get("writes").orElseThrow().toJava(Long.class) == 1
                            && !watch.registered(plain) && !watch.invalidated(plain),
                    "写入只执行一次，不登记监听");

            var notifications = new AtomicInteger();
            var dirty = new DirtyMarkTransfer(notifications::incrementAndGet);
            check(success(watch.execute("inspect test", dirty)).get("watch").orElseThrow().toJava(Boolean.class) && watch.watching(dirty),
                    "末尾标记应由后端注入");
            var closed = new AtomicInteger();
            Runnable onClose = closed::incrementAndGet;
            watch.onClose(dirty, onClose);
            query.changes.markDirty();
            check(dirty.markClean() && notifications.get() == 1, "查询未转发变化");
            query.fail = true;
            reply(watch.execute("inspect test", dirty), Code.EXECUTION_FAILED);
            check(watch.watching(dirty) && !watch.invalidated(dirty) && closed.get() == 0, "查询失败不能抢先关闭回执接收方");
            query.fail = false;
            success(watch.execute("inspect test", dirty));
            check(query.changes.size() == 1, "刷新应复用同一标记");
            var write = MethodHandles.lookup().findVirtual(Query.class, "write",
                    MethodType.methodType(DataObject.class, DataObject.class));
            backend.registerCommand("inspect test", "query", write);
            check(closed.get() == 1 && !watch.watching(dirty), "新增固定入口遮挡参数查询后应关闭原监听");
            reply(watch.execute("inspect test", dirty), Code.COMMAND_DISABLED);
            check(query.writes == 1, "过期刷新重放了新的写入入口");
            query.changes.markDirty();
            check(!dirty.isDirty(), "原数据源仍在通知已失效的监听");

            var owned = new DirtyMarkTransfer();
            success(watch.execute("account", owned));
            watch.onClose(owned, onClose);
            server.putAccount(first, account.with("title", fromJava(CODEC, "changed")));
            check(success(watch.execute("account", owned)).get("title").orElseThrow().toJava(String.class).equals("changed"),
                    "同一账号更新资料不应中止监听");
            server.bindAccount(player, second);
            server.bindAccount(player, first);
            query.changes.markDirty();
            check(!owned.isDirty() && !watch.watching(owned) && closed.get() == 2, "切号后旧订阅不能复活");
            reply(watch.execute("account", owned), Code.FORBIDDEN);

            var local = new DirtyListeners();
            var forward = MethodHandles.lookup().findStatic(BackendCommandCheck.class, "forwardQuery",
                    MethodType.methodType(DataObject.class, DataObject.class, DirtyListeners.class, DataObject.class, DirtyMarkTransfer.class));
            backend.registerCommand("relay <value>", "remote", forward.bindTo(empty).bindTo(local));
            var remote = new DirtyMarkTransfer();
            check(success(watch.execute("relay hello", remote)).get("forwarded").orElseThrow().toJava(Boolean.class), "转发回执被重复包装");
            watch.onClose(remote, onClose);
            local.markDirty();
            check(remote.markClean(), "转发桩没有收到本地监听标记");
            watch.unwatch(remote);
            watch.unwatch(remote);
            local.markDirty();
            check(!remote.isDirty() && closed.get() == 3, "注销后仍收到通知或重复关闭");
            watch.onClose(remote, onClose);
            check(closed.get() == 4, "已失效的监听应立即通知");

            var retired = new DirtyMarkTransfer();
            success(watch.execute("inspect old", retired));
            watch.onClose(retired, onClose);
            check(backend.unregisterCommand("inspect <name>") && closed.get() == 5, "注销指令应立即关闭订阅");
            backend.registerCommand("inspect <name>", "query", write);
            reply(watch.execute("inspect old", retired), Code.COMMAND_DISABLED);
            check(query.writes == 1, "注销后的刷新改投了同名新指令");
            Reference.reachabilityFence(onClose);
            checkAccountWatches(register, server, player, second);
        }
    }

    private static void checkAccountWatches(BackendMethodRegister register, ServerDatabaseRegistryImpl server,
                                            UUID player, UUID next) {
        var backend = new ServerBackend(CODEC, () -> Side.CLIENT,
                () -> { throw new AssertionError("显式绑定不应读取默认账号"); });
        register.install(Side.SERVER, backend);
        backend.init(new org.blackhuhu.commandsystem.util.data_object.DataObject());
        var bound = server.forPlayer(player);
        var client = new BackendRegistryImpl(Side.CLIENT, CODEC, () -> Side.CLIENT, () -> bound);
        register.install(Side.CLIENT, client);
        reply(client.executeForAccount(bound, "write", null), Code.FORBIDDEN);
        var denied = new DirtyMarkTransfer();
        reply(backend.executeForAccount(server, "write", denied), Code.FORBIDDEN);
        check(!backend.registered(denied) && !backend.invalidated(denied), "首次拒绝的回执被误判为已取消");
        var selected = success(backend.executeForAccount(bound, "account", null));
        check(selected.get("accountId").orElseThrow().toJava(UUID.class).equals(bound.account().get("accountId").orElseThrow().toJava(UUID.class)),
                "服务端指令没有使用调用方的真实绑定");
        var query = (Query) backend.get("query", Module.class).orElseThrow();
        var dirty = new DirtyMarkTransfer();
        var pending = backend.executeForAccount(bound, "deferred", dirty);
        var plain = backend.executeForAccount(bound, "deferred", null);
        check(backend.registered(dirty) && !backend.watching(dirty) && !backend.invalidated(dirty),
                "首次异步读取应先登记，成功后再激活");
        var count = new AtomicInteger();
        Runnable close = count::incrementAndGet;
        backend.onClose(dirty, close);
        query.changes.markDirty();
        check(backend.unregisterCommand("deferred") && count.get() == 1 && backend.invalidated(dirty)
                && !backend.registered(dirty) && pending.toCompletableFuture().isDone(),
                "注销未立即终止在途监听");
        reply(pending, Code.UNAVAILABLE);
        check(!plain.toCompletableFuture().isDone() && !query.deferred.isDone(), "注销监听中断了原业务");
        server.bindAccount(player, next);
        reply(backend.executeForAccount(bound, "write", null), Code.FORBIDDEN);
        query.deferred.complete(new org.blackhuhu.commandsystem.util.data_object.DataObject());
        reply(plain, Code.FORBIDDEN);
        check(!dirty.isDirty() && query.writes == 0 && count.get() == 1, "旧身份执行了写入或迟到结果复活了监听");
        Reference.reachabilityFence(close);
    }

    private static void checkModuleKeys(BackendRegistry backend, MethodHandle method) {
        check(backend.release("work"), "检查按键绑定前释放原实例");
        backend.registerCommand("copy <id:long>", "copy", method);
        reject(backend, "copy 7", Code.UNKNOWN_COMMAND);
        backend.registerBackendMethod("copy", new ModuleHandle<>(Work.class));
        check(run(backend, "copy 7").get("id").orElseThrow().toJava(Long.class) == 7, "补齐模块后立即可用");
        check(!backend.release("work") && backend.release("copy"), "同类的两个模块只加载指令指定的键");
    }

    private static void checkReplacement(BackendRegistry backend, MethodHandle info, MethodHandle forward,
                                         DataObject empty) throws Exception {
        backend.registerCommand("route <name>", "remote", forward);
        backend.registerCommand("route gone", "copy", info);
        backend.registerCommand("route gone more", "remote", forward);
        backend.registerCommand("route shared", "copy", info);
        check(backend.unregisterCommand("route shared"), "注销固定词入口");
        disabled(backend, "route shared");
        backend.registerCommand("route shared", "remote", forward);
        backend.registerCommand("route args [items] {options}", "copy", info);
        check(backend.unregisterCommand("route args <items:list> <options:object>"), "容器简写与显式类型等价");

        int before = created.get();
        var replacement = new ModuleHandle<>(Replacement.class);
        backend.registerBackendMethod("copy", replacement);
        disabled(backend, "copy 7");
        disabled(backend, "route gone");
        check(!backend.unregisterCommand("route gone"), "旧模块的入口已经失效");
        check(run(backend, "route gone more").get("forwarded").orElseThrow().toJava(Boolean.class), "禁用前缀不影响其他模块的下级指令");
        check(run(backend, "route shared").get("forwarded").orElseThrow().toJava(Boolean.class), "换版不能禁用已转给其他键的路径");
        check(run(backend, "route other").get("name").orElseThrow().toJava(String.class).equals("other"), "失效的固定词只保留自己的路径");
        check(created.get() == before, "替换和命中失效入口都不应构造模块");

        var lookup = MethodHandles.lookup();
        var echo = lookup.findVirtual(Replacement.class, "echo", MethodType.methodType(DataObject.class, DataObject.class));
        backend.registerCommand("copy <name:string>", "copy", echo);
        var copied = run(backend, "copy hello");
        check(copied.get("name").orElseThrow().toJava(String.class).equals("hello")
                && copied.get("initial").orElseThrow().toJava(DataObject.class).get("round").orElseThrow().toJava(Long.class) == 2,
                "同路径换版应采用新方法及参数，并继承最近一次初始化快照");
        check(created.get() == before + 1, "新模块首次调用只构造一次");
        check(!backend.unregisterCommand("copy <id:long>"), "旧模板不能注销新入口");
        backend.init(empty);
        disabled(backend, "route gone");

        var wait = lookup.findVirtual(Replacement.class, "waitForResult",
                MethodType.methodType(CompletionStage.class, DataObject.class));
        backend.registerCommand("route wait", "copy", wait);
        var waiting = backend.execute("route wait");
        var result = replacement.get().result;
        backend.registerBackendMethod("copy", new ModuleHandle<>(Work.class));
        disabled(backend, "route wait");
        disabled(backend, "copy hello");
        backend.registerCommand("route wait", "copy", info);
        check(run(backend, "route wait").values().isEmpty(), "新调用应直接命中新模块");
        result.complete(empty);
        check(success(waiting) == empty, "换版前开始的调用可以正常结束");
    }

    private static void checkRegistrations(BackendRegistry backend, MethodHandle method) {
        for (String invalid : List.of("unit <other:long> info", "same <arg> <arg:long>", "bad <arg", "bad <arg:unknown>")) {
            try {
                backend.registerCommand(invalid, "work", method);
                throw new AssertionError("接受了非法或冲突模板 " + invalid);
            } catch (IllegalArgumentException expected) {
                check(run(backend, "unit 42 info").get("id").orElseThrow().toJava(String.class).equals("42"), "冲突不能破坏原路径");
            }
        }

        check(!backend.unregisterCommand("unit <other> info") && !backend.unregisterCommand("unit <id:long> info"),
                "注销必须核对原参数名和参数类型");
        check(backend.unregisterCommand("  unit   <id>  info ") && !backend.unregisterCommand("unit <id> info"),
                "注销忽略多余空白，重复注销返回 false");
        disabled(backend, "unit 42 info");
        check(run(backend, "unit 42 remove").get("name").orElseThrow().toJava(String.class).equals("42"), "保留共享参数节点的另一分支");
        check(backend.unregisterCommand("unit set"), "注销作为前缀的命令");
        disabled(backend, "unit set");
        check(run(backend, "unit set [] {}").get("items").orElseThrow().toJava(List.class).isEmpty(), "保留更长路径");
        backend.registerCommand("unit <newId:long> info", "work", method);
        check(run(backend, "unit 42 info").get("newId").orElseThrow().toJava(Long.class) == 42, "覆盖失效入口后立即采用新参数");
    }

    private static DataObject run(BackendRegistry backend, String input) {
        return success(backend.execute(input));
    }

    private static DataObject success(CompletionStage<DataObject> stage) {
        var result = reply(stage, Code.SUCCESS);
        check(result.get("message").orElseThrow().toJava(String.class).isEmpty(), "成功消息应为空");
        return result.get("data").orElseThrow().toJava(DataObject.class);
    }

    private static void disabled(BackendRegistry backend, String input) {
        var failure = reject(backend, input, Code.COMMAND_DISABLED);
        check("指令已失效".equals(failure.get("message").orElseThrow().toJava(String.class)), "应明确报告失效指令 " + input);
    }

    private static DataObject reject(BackendRegistry backend, String input, Code expected) {
        var result = reply(backend.execute(input), expected);
        check(!result.get("message").orElseThrow().toJava(String.class).isBlank(), "缺少错误说明 " + input);
        check(result.get("data").orElseThrow().current().isNull(), "失败结果不能包含业务数据 " + input);
        return result;
    }

    private static DataObject reply(CompletionStage<DataObject> stage, Code expected) {
        var result = stage.toCompletableFuture().join();
        check(result.values().keySet().equals(Set.of("code", "message", "data")), "指令回执应恰有三个字段");
        String code = result.get("code").orElseThrow().toJava(String.class);
        check(code.equals(expected.name()), "期待 " + expected + "，实际 " + code);
        return result;
    }

    private static void check(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }
}
