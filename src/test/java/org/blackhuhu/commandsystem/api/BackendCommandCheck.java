package org.blackhuhu.commandsystem.api;

import org.blackhuhu.commandsystem.api.backend.CommandFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterBackend;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterCommand;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.ClientBackend;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.CommandFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.ServerBackend;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** 两端启动和收包由夹具驱动。业务调用只使用人工定义的四个接口。 */
public final class BackendCommandCheck {
    static final CallIdentity.SystemIdentity SYSTEM = new CallIdentity.SystemIdentity() {};
    static final AtomicLong clock = new AtomicLong();

    static abstract class Module implements BackendMethod {
        @Override public void init(DataObject data) {}
        @Override public void saveOnRelease() {}
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public boolean release(String key) { return false; }
    }

    @Version("1.10") @RegisterBackend(key = "work", side = Side.SERVER)
    static final class Work extends Module implements CommandFunction {
        static int constructed, initialized, saved;
        String name;

        Work() { constructed++; }

        @Override public void init(DataObject data) {
            initialized++;
            name = text(data, "name");
        }

        @Override public void saveOnRelease() { saved++; }

        @Override @RegisterCommand(template = "unit set", side = Side.SERVER)
        public CompletionStage<DataObject> function(CommandFrame frame, DataObject input) {
            check(input.values().isEmpty() && frame.getIdentity() instanceof CallIdentity.SystemIdentity,
                    "主机身份或无参输入错误");
            return done(object("name", name));
        }

        @RegisterCommand(template = "unit set [items] {options}", side = Side.SERVER)
        private CompletionStage<DataObject> set(DataObject args) { return done(args); }

        @RegisterCommand(template = "unit fixed info", side = Side.SERVER)
        private CompletionStage<DataObject> fixed(DataObject args) { return done(object("literal", true)); }

        @RegisterCommand(template = "unit <id> info", side = Side.SERVER)
        private CompletionStage<DataObject> info(DataObject args) { return done(args); }

        @RegisterCommand(template = "unit <name> remove", side = Side.SERVER)
        private CompletionStage<DataObject> remove(DataObject args) { return done(args); }

        @RegisterCommand(template = "gear pin <slot:long>", side = Side.SERVER)
        private CompletionStage<DataObject> slot(DataObject args) { return done(args); }

        @RegisterCommand(template = "gear <name> <arg>", side = Side.SERVER)
        private CompletionStage<DataObject> fallback(DataObject args) { return done(args); }

        @RegisterCommand(template = "config <name:string> <n:long> <enabled:boolean> <scale:double>", side = Side.SERVER)
        private CompletionStage<DataObject> config(DataObject args) { return done(args); }
    }

    static ClientBackend client() { return org.blackhuhu.commandsystem.backend.ClientBackend.getInstance(); }
    static ServerBackend server() { return org.blackhuhu.commandsystem.backend.ServerBackend.getInstance(); }

    public static void main(String[] args) throws Exception {
        BackendRegistrationCheck.scan();
        unavailable();
        var clientHost = org.blackhuhu.commandsystem.backend.ClientBackend.Lifecycle.start(Runnable::run, clock::get);
        var serverHost = org.blackhuhu.commandsystem.backend.ServerBackend.Lifecycle.start(Runnable::run, clock::get);
        var previous = server();
        try {
            BackendRegistrationCheck.run();
            input();
            BackendFrameCheck.run();
            new BackendNetworkCheck(clientHost, serverHost).run();
        } finally {
            org.blackhuhu.commandsystem.backend.ServerBackend.Lifecycle.stop();
            org.blackhuhu.commandsystem.backend.ClientBackend.Lifecycle.stop();
        }
        unavailable();
        org.blackhuhu.commandsystem.backend.ServerBackend.Lifecycle.start(Runnable::run, clock::get);
        try {
            check(server() != previous, "重启后复用了旧注册表");
            expect(previous.function(SYSTEM, "unit set"), "UNAVAILABLE");
            server().update("work", object("name", "reopened"));
            check(text(call("unit set"), "name").equals("reopened"), "新端初始化");
        } finally {
            org.blackhuhu.commandsystem.backend.ServerBackend.Lifecycle.stop();
        }
        BackendRegistrationCheck.conflict();
        System.out.println("BackendCommandCheck passed");
    }

    private static void unavailable() {
        try {
            client();
            throw new AssertionError("客户端未启动");
        } catch (IllegalStateException expected) {}
        try {
            server();
            throw new AssertionError("服务端未启动");
        } catch (IllegalStateException expected) {}
    }

    private static void input() throws Exception {
        expect(client().function(SYSTEM, "unit set"), "UNKNOWN_COMMAND");
        expect(server().function(SYSTEM, "old"), "UNKNOWN_COMMAND");
        expect(server().function(null, "unit set"), "FORBIDDEN");
        expect(server().function(SYSTEM, "unit set []"), "UNKNOWN_COMMAND");
        for (var s : List.of("", "unit set [", "unit set []{}", "unit set {} {}", "unit set [] []",
                "unit set [] {\"a\":1,\"a\":2}", "config a 1 TRUE 1", "config a 1 true NaN", "config a 1 true 1e500"))
            expect(server().function(SYSTEM, s), "INVALID_ARGUMENT");
        check(Work.constructed == 0, "无效路径不应构造后端");
        var latest = object("name", "latest");
        server().update("work", object("name", "first"));
        server().update("work", latest);
        latest.put("name", "changed");
        check(Work.constructed == 0 && !server().release("work"), "更新触发了构造");
        check(text(call("unit set"), "name").equals("latest"), "前缀执行与最新初值");
        check(call("unit fixed info").get("literal").isPresent(), "固定词优先");
        check(text(call("unit 42 info"), "id").equals("42"), "参数字段按终点绑定");
        check(text(call("unit 42 remove"), "name").equals("42"), "共享参数路径");
        check(text(call("unit fixed remove"), "name").equals("fixed"), "固定词走不通时回退");
        expect(server().function(SYSTEM, "gear pin invalid"), "INVALID_ARGUMENT");
        var config = call("config \"a b\" -5 false 3.5");
        check(text(config, "name").equals("a b") && number(config, "n") == -5
                && !config.get("enabled").orElseThrow().toJava(Boolean.class)
                && config.get("scale").orElseThrow().toJava(Double.class) == 3.5, "类型转换");
        var set = call("unit set [1, \"a b\", null] {\"key\":\"a } b\"}");
        check(set.get("items").orElseThrow().toJava(List.class).size() == 3
                && text(set.get("options").orElseThrow().toJava(DataObject.class), "key").equals("a } b"), "JSON");
        check(Work.constructed == 1 && Work.initialized == 1, "同一后端重复初始化");
        server().update("work", object("name", "new"));
        check(Work.initialized == 2 && text(call("unit set"), "name").equals("new"), "刷新实例");
        check(server().release("work") && Work.saved == 1, "空闲释放");
        check(text(call("unit set"), "name").equals("new") && Work.constructed == 2, "按新初值重建");
        System.out.println("Backend matching, binding and lifecycle passed");
    }

    static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    static DataObject object(String key, Object value) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of(key, value));
    }

    static CompletionStage<DataObject> done(DataObject data) { return CompletableFuture.completedFuture(data); }
    static DataObject await(CompletionStage<DataObject> pending) throws Exception {
        return pending.toCompletableFuture().get(5, TimeUnit.SECONDS);
    }
    static DataObject call(String input) throws Exception { return await(server().function(SYSTEM, input)); }
    static String text(DataObject value, String key) {
        return value.get(key).orElseThrow(() -> new AssertionError("缺少 " + key + " / " + value.values().keySet()))
                .toJava(String.class);
    }
    static long number(DataObject value, String key) { return value.get(key).orElseThrow().toJava(Long.class); }
    static void expect(CompletionStage<DataObject> result, String code) throws Exception {
        var actual = text(await(result), "errorCode");
        check(code.equals(actual), "期望 " + code + " 实际 " + actual);
    }
}
