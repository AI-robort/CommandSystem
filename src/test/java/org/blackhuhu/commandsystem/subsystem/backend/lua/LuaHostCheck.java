package org.blackhuhu.commandsystem.subsystem.backend.lua;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.modscan.ModClassVisitor;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.backend.lua.LuaApiHost;
import org.blackhuhu.commandsystem.api.backend.lua.LuaCallable;
import org.blackhuhu.commandsystem.api.backend.lua.LuaCallable.RunThread;
import org.blackhuhu.commandsystem.api.backend.lua.LuaExecutor;
import org.blackhuhu.commandsystem.api.backend.lua.LuaFunctionRegistry.Context;
import org.blackhuhu.commandsystem.api.backend.lua.LuaFunctionRegistry.Handler;
import org.blackhuhu.commandsystem.api.backend.lua.LuaKernel;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.auto_register.file_web.LuaFileNodeFactory;
import org.blackhuhu.commandsystem.auto_register.lua.CoreLuaHost;
import org.blackhuhu.commandsystem.register_list.BackendMethodRegister;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.LuaApiHostRegister;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebRuntime;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.ClientLuaSave;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.LuaCodeLibraryImpl;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;
import org.objectweb.asm.ClassReader;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;

/** 用 FML 实际注解数据验证按端装配、反射签名、异步返回和失败回滚。 */
public final class LuaHostCheck {
    private static int instances;
    private static int factories;

    @Version("1") @BackendMethod(key = "probe", side = Side.SERVER)
    private static final class Probe extends DatabaseRegistryImpl {
        @Command(template = "who", side = Side.SERVER)
        private DataObject who(ServerDatabaseRegistry bound, DataObject args) { return bound.account(); }
    }

    @Version("1.9") @LuaApiHost(key = "demo", prefix = "host")
    private static class Old {
        Old() { throw new AssertionError("落选宿主不应构造"); }
        @LuaCallable public int stale() { return 1; }
    }

    @Version("1.10") @LuaApiHost(key = "demo", prefix = "host")
    private static class Demo {
        Demo() { instances++; }

        @LuaCallable private int add(int n, short delta) { return n + delta; }
        @LuaCallable private String nullable(String input) { return input; }
        @LuaCallable private void nothing() {}
        @LuaCallable private String fail() { throw new IllegalStateException("原始异常"); }
        @LuaCallable private long ref(LuaRef caller) { return caller == null ? 0 : 1; }
        @LuaCallable private String labels(List<Integer> numbers, Map<String, List<String>> map) {
            return (numbers.getFirst() + 1) + map.get("label").getFirst();
        }

        @LuaCallable(prefix = "other", name = "items")
        private CompletionStage<List<Integer>> list() { return CompletableFuture.completedFuture(List.of(1, 2)); }

        @LuaCallable(runThread = RunThread.MINECRAFT)
        private boolean main(Context ctx) { return ctx.ref().isEmpty(); }

        @LuaCallable(factory = true) private Handler echo(LuaKernel kernel) {
            factories++;
            return (ctx, args) -> CompletableFuture.completedFuture(args);
        }

        @LuaCallable(runSide = Side.CLIENT, factory = true)
        private Handler client(LuaKernel kernel) { throw new AssertionError("不应在服务端装配客户端宿主"); }
    }

    @Version("2") @LuaApiHost(clientOnly = true, prefix = "client")
    private static class Client {
        Client() { throw new AssertionError("独立服务端不应构造客户端专属宿主"); }
        @LuaCallable public String test() { return "client"; }
    }

    @Version("1") @LuaApiHost(prefix = "bad")
    private static class BadType {
        @LuaCallable public void forbidden(Thread thread) {}
    }

    @Version("1") @LuaApiHost(prefix = "bad")
    private static class BadThread {
        @LuaCallable(runThread = RunThread.MINECRAFT) public void forbidden(LuaRef ref) {}
    }

    @Version("1") @LuaApiHost(prefix = "bad")
    private static class BadOverload {
        @LuaCallable public void duplicate(int x) {}
        @LuaCallable public void duplicate(String x) {}
    }

    public static void main(String[] args) throws Exception {
        var objects = DataObjectTypeRegister.builtins().create();
        var codec = objects.registry();
        var nil = objects.builder().putNull("v").build().get("v").orElseThrow();
        var main = new ArrayDeque<Runnable>();
        var delay = new CompletableFuture<Void>();
        var executor = (LuaExecutor) Proxy.newProxyInstance(LuaHostCheck.class.getClassLoader(), new Class[]{LuaExecutor.class},
                (self, method, params) -> {
                    check(method.getName().equals("delay") && params[0].equals(5L), "定时器参数");
                    return delay;
                });
        var kernel = (LuaKernel) Proxy.newProxyInstance(LuaHostCheck.class.getClassLoader(), new Class[]{LuaKernel.class},
                (self, method, params) -> switch (method.getName()) {
                    case "side" -> Side.SERVER;
                    case "executor" -> executor;
                    default -> throw new AssertionError(method);
                });
        var ref = (LuaRef) Proxy.newProxyInstance(LuaHostCheck.class.getClassLoader(), new Class[]{LuaRef.class},
                (self, method, params) -> { throw new AssertionError(method); });
        var command = new CompletableFuture<DataObject>();
        Context context = new Context() {
            private final UUID id = UUID.randomUUID();
            @Override public Side source() { return Side.SERVER; }
            @Override public UUID callId() { return id; }
            @Override public Optional<LuaRef> ref() { return Optional.of(ref); }
            @Override public DatabaseRegistry database() { throw new AssertionError(); }
            @Override public CompletionStage<DataObject> execute(String input) {
                check(input.equals("query"), "指令文本");
                return command;
            }
        };

        var bridge = scan(CoreLuaHost.class, Old.class, Demo.class, Client.class);
        check(instances == 0 && factories == 0, "扫描阶段不能构造宿主和工厂");
        var registry = new LuaFunctionRegistryImpl(kernel, codec, main::add);
        registry.reload(bridge);
        check(instances == 1 && factories == 1, "每个本地宿主及工厂只构造一次");
        check(registry.prefixes().equals(Set.of("host", "other", "command", "flow")), "装配错误的前缀");
        check(!registry.byPrefix("host").contains("stale") && !registry.byPrefix("host").contains("client"), "残留旧版或异端方法");
        check(registry.byPrefix("other").equals(Set.of("items")), "方法级前缀和别名");

        var two = codec.fromJava(2);
        var results = registry.invoke("host", "add", context, List.of(two, codec.fromJava(3.0))).toCompletableFuture().join();
        check(codec.toJava(results.getFirst(), Long.class) == 5L, "整数精确转换");
        for (DataValue invalid : List.of(nil, codec.fromJava(1.2), codec.fromJava(32768))) {
            expectFailure(() -> registry.invoke("host", "add", context, List.of(two, invalid)).toCompletableFuture().join());
        }
        var nested = registry.invoke("host", "labels", context, List.of(codec.fromJava(List.of(2)),
                codec.fromJava(Map.of("label", List.of("号"))))).toCompletableFuture().join();
        check(codec.toJava(nested.getFirst(), String.class).equals("3号"), "泛型嵌套列表和映射");
        check(registry.invoke("host", "nullable", context, List.of(nil)).toCompletableFuture().join().getFirst().isNull(), "nil");
        check(registry.invoke("host", "nothing", context, List.of()).toCompletableFuture().join().isEmpty(), "void");
        check(registry.invoke("host", "ref", context, List.of()).toCompletableFuture().join().equals(List.of(codec.fromJava(1))), "注入 Ref");
        var argsWithNil = List.of(nil, two, nil);
        check(registry.invoke("host", "echo", context, argsWithNil).toCompletableFuture().join().equals(argsWithNil), "多返回值保留 nil");
        check(registry.invoke("other", "items", context, List.of()).toCompletableFuture().join().size() == 1, "列表只返回一个值");
        expectFailure(() -> registry.invoke("host", "main", context, List.of(), true).toCompletableFuture().join());
        check(main.isEmpty(), "串行段已拒绝的游戏任务不能入队");
        var task = registry.invoke("host", "main", context, List.of()).toCompletableFuture();
        check(!task.isDone() && main.size() == 1, "主线程调用须排队");
        main.remove().run();
        check(codec.toJava(task.join().getFirst(), Boolean.class), "主线程不能持有 Ref");
        var wait = registry.invoke("flow", "sleep", context, List.of(codec.fromJava(5))).toCompletableFuture();
        check(!wait.isDone(), "定时器未完成前不能返回");
        delay.complete(null);
        check(wait.join().isEmpty(), "等待完成后返回零个值");
        var response = registry.invoke("command", "exec", context, List.of(codec.fromJava("query"))).toCompletableFuture();
        check(!response.isDone() && registry.unregister("command", "exec"), "请求已发出后注销");
        expectFailure(() -> registry.invoke("command", "exec", context, List.of(codec.fromJava("query"))).toCompletableFuture().join());
        command.complete(objects.fromMap(Map.of("code", 0)));
        check(codec.toJava(response.join().getFirst(), DataObject.class).getInt("code") == 0, "注销不影响在途调用");
        check(factories == 1, "工厂不应按调用重建");
        try {
            registry.invoke("host", "fail", context, List.of()).toCompletableFuture().join();
            throw new AssertionError("缺少异常");
        } catch (CompletionException error) {
            check(error.getCause() instanceof IllegalStateException && error.getCause().getMessage().equals("原始异常"), "保留原始宿主异常");
        }

        Handler echo = (ctx, input) -> CompletableFuture.completedFuture(input);
        registry.register("manual", "echo", Side.COMMON, RunThread.LUA, echo);
        expectFailure(() -> registry.register("manual", "echo", Side.COMMON, RunThread.LUA, echo));
        expectFailure(() -> registry.register("math", "test", Side.COMMON, RunThread.LUA, echo));
        expectFailure(() -> registry.register("manual", "end", Side.COMMON, RunThread.LUA, echo));
        expectFailure(() -> registry.register("manual", "proxy", Side.CLIENT, RunThread.LUA, echo));
        for (var invalid : List.of(BadType.class, BadThread.class, BadOverload.class)) {
            var bad = scan(invalid);
            expectFailure(() -> registry.reload(bad));
            check(registry.byPrefix("host").contains("add") && registry.byPrefix("bad").isEmpty(), "装配失败应当回滚");
        }
        registry.reload();
        check(registry.byPrefix("host").isEmpty() && registry.byPrefix("manual").contains("echo")
                && registry.byPrefix("command").contains("exec"), "刷新替换自动声明并保留手工登记");
        backend(objects);
        System.out.println("LuaHostCheck passed");
    }

    /** 在加载 Cobalt Mixin 的运行测试中验证真实 Ref 释放后空存档仍会写回。 */
    static void clientSave(LuaKernel kernel, DataObjectCodec objects) throws Exception {
        Path root = Files.createTempDirectory(Path.of("."), "lua-client-");
        Path file = root.resolve("client-lua.dat");
        Path script = root.resolve("scripts/idle.lua");
        try {
            Files.createDirectories(script.getParent());
            Files.writeString(script, "counter = 3\ncleared = nil\n");
            UUID id;
            try (var db = local(kernel, objects, root)) {
                var save = new ClientLuaSave(file, objects);
                save.load(db);
                save.save(db);
                check(db.luaSnapshot() == null && Files.notExists(file), "首次启动不能实例化空库");
                var lib = db.get(LuaCodeLibrary.KEY, LuaCodeLibrary.class).orElseThrow();
                id = lib.instantiate("idle.lua").refKey();
                save.save(db);
                check(Files.size(file) > 0, "客户端存档未写入");
            }
            try (var db = local(kernel, objects, root)) {
                var save = new ClientLuaSave(file, objects);
                save.load(db);
                save.load(db);
                var values = db.luaSnapshot().refs().get(id).root().values();
                check(values.getInt("counter") == 3 && values.get("cleared").orElseThrow().isNull(), "空闲 Ref 的私有值没有恢复");
                db.get(LuaCodeLibrary.KEY, LuaCodeLibrary.class).orElseThrow().ref(id).orElseThrow().close();
                check(db.release(LuaCodeLibrary.KEY), "清空后代码库应可释放");
                save.save(db);
                check(db.luaSnapshot() == null, "清空存档不能重新加载代码库");
            }
            try (var db = local(kernel, objects, root)) {
                new ClientLuaSave(file, objects).load(db);
                check(db.luaSnapshot() == null, "旧存档已清空，不应恢复之前的 Ref");
                byte[] corrupted = {1, 2, 3};
                Files.write(file, corrupted);
                var save = new ClientLuaSave(file, objects);
                save.load(db);
                db.get(LuaCodeLibrary.KEY, LuaCodeLibrary.class).orElseThrow().instantiate("idle.lua");
                save.save(db);
                check(Arrays.equals(corrupted, Files.readAllBytes(file)), "读取损坏后不能覆盖旧档");
            }
        } finally {
            Files.deleteIfExists(script);
            Files.deleteIfExists(script.getParent());
            Files.deleteIfExists(file);
            Files.deleteIfExists(root);
        }
    }

    private static DatabaseRegistryImpl local(LuaKernel kernel, DataObjectCodec objects, Path root) {
        var database = new DatabaseRegistryImpl();
        database.registerDatabaseMethod(FileWeb.KEY, new ModuleHandle<>(FileWebImpl.class));
        database.registerDatabaseMethod(LuaCodeLibrary.KEY, new ModuleHandle<>(LuaCodeLibraryImpl.class));
        database.attachFileWeb(new FileWebRuntime(root.resolve("scripts"), () -> path -> Optional.empty(), suffix -> new LuaFileNodeFactory()));
        database.attachLua(kernel, objects);
        database.init(objects.builder().build());
        return database;
    }

    private static void backend(DataObjectCodec objects) throws Exception {
        var bridge = new BackendMethodRegister();
        for (var type : List.of(LuaKernelImpl.class, Probe.class)) {
            for (var item : annotations(type).getAnnotations()) {
                if (item.annotationType().getClassName().equals(BackendMethod.class.getName())) {
                    bridge.register(item, Dist.DEDICATED_SERVER, "test", type.getDeclaredAnnotation(Version.class).value());
                }
            }
        }
        var backend = bridge.create(Side.SERVER, objects, () -> Side.CLIENT,
                () -> { throw new AssertionError("不应使用其他调用的绑定"); });
        backend.init(objects.builder().build());
        try (var kernel = (LuaKernelImpl) backend.get(LuaKernel.KEY, LuaKernel.class).orElseThrow();
             var database = new ServerDatabaseRegistryImpl()) {
            check(kernel.side() == Side.SERVER && !backend.release(LuaKernel.KEY), "运行期核心不能空闲释放");
            var player = UUID.randomUUID();
            var first = UUID.randomUUID();
            var second = UUID.randomUUID();
            for (var account : List.of(first, second)) {
                database.putAccount(account, objects.builder().put("accountId", account).put("playerId", player).build());
            }
            var old = database.storageByPlayer(player).orElseThrow();
            check(kernel.commands.apply(old, "who").toCompletableFuture().join().getObject("data")
                    .get("accountId", UUID.class).equals(first), "使用当前帧的账号");
            database.bindAccount(player, second);
            check(kernel.commands.apply(old, "who").toCompletableFuture().join().getString("code").equals("FORBIDDEN"),
                    "过期绑定不能跟随切号");
            var current = database.storageByPlayer(player).orElseThrow();
            check(kernel.commands.apply(current, "who").toCompletableFuture().join().getObject("data")
                    .get("accountId", UUID.class).equals(second), "不能缓存首个账号");
        }
    }

    private static ModFileScanData annotations(Class<?> host) throws Exception {
        var data = new ModFileScanData();
        var visitor = new ModClassVisitor();
        new ClassReader(host.getName()).accept(visitor, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        visitor.buildData(data.getClasses(), data.getAnnotations());
        return data;
    }

    private static LuaApiHostRegister scan(Class<?>... hosts) throws Exception {
        var result = new LuaApiHostRegister();
        for (Class<?> host : hosts) {
            for (var item : annotations(host).getAnnotations()) {
                if (item.annotationType().getClassName().equals(LuaApiHost.class.getName())) {
                    result.register(item, Dist.DEDICATED_SERVER, "test", host.getDeclaredAnnotation(Version.class).value());
                }
            }
        }
        return result;
    }

    private static void expectFailure(Runnable action) {
        try {
            action.run();
            throw new AssertionError("应当拒绝该操作");
        } catch (IllegalArgumentException | CompletionException expected) {
            // 参数在装配时同步拒绝，调用异常经完成阶段返回。
        }
    }

    private static void check(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }
}
