package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterBackend;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterCommand;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.ClientBackend;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.ServerBackend;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.util.concurrent.CompletionStage;

import static org.blackhuhu.commandsystem.api.BackendCommandCheck.*;

final class BackendRegistrationCheck {
    @Version("1.9") @RegisterBackend(key = "work", side = Side.SERVER)
    static class Older extends BackendCommandCheck.Module {
        @RegisterCommand(template = "old", side = Side.SERVER)
        static void obsolete() { throw new AssertionError(); }
    }

    @RegisterBackend(key = "missing", side = Side.CLIENT)
    static final class Missing {}

    @Version("1") @RegisterBackend(key = "conflict", side = Side.SERVER)
    static class Conflict extends BackendCommandCheck.Module {
        @RegisterCommand(template = "unit <other:long> info", side = Side.SERVER)
        CompletionStage<DataObject> other(DataObject data) { return done(data); }
    }

    @Version("1") @RegisterBackend(key = "common", side = Side.COMMON)
    static class Common extends BackendCommandCheck.Module {
        int uses;
        @RegisterCommand(template = "side", side = Side.CLIENT)
        CompletionStage<DataObject> clientOnly(DataObject args) { return done(object("n", (long) ++uses)); }
        @RegisterCommand(template = "side", side = Side.SERVER)
        CompletionStage<DataObject> serverOnly(DataObject args) { return done(object("n", (long) ++uses)); }
    }

    static class Manual extends BackendCommandCheck.Module {
        static int constructed;
        Manual() { constructed++; }
        @RegisterCommand(template = "manual", side = Side.SERVER, caller = RegisterCommand.Caller.SYSTEM)
        CompletionStage<DataObject> fire(DataObject args) { return done(args); }
        static CompletionStage<DataObject> invalid(DataObject args) { return done(args); }
        CompletionStage<String> wrong(DataObject args) { return null; }
    }

    static class Retry extends BackendCommandCheck.Module {
        static int constructed;
        static boolean saveFails = true;
        Retry() { constructed++; }
        @Override public void init(DataObject data) {
            if (constructed == 1) throw new IllegalStateException("first init");
        }
        @Override public void saveOnRelease() {
            if (saveFails) throw new IllegalStateException("first save");
        }
        CompletionStage<DataObject> test(DataObject args) { return done(object("ok", true)); }
    }

    static void scan() throws Exception {
        var rules = RegistryScan.rules();
        check(rules.containsKey(RegisterBackend.class.getName()) && !rules.containsKey(RegisterCommand.class.getName()),
                "后端按类选版，指令随上级扫描");
        RegistryScan.scan(VersionRegistrationCheck.read(Work.class, Common.class, BackendFrameCheck.Actions.class,
                BackendNetworkCheck.Client.class, BackendNetworkCheck.Server.class), Dist.CLIENT, "test", rules);
        RegistryScan.scan(VersionRegistrationCheck.read(Older.class, Missing.class), Dist.CLIENT, "old", rules);
        RegistryScan.registerMembers(rules, Dist.CLIENT);
    }

    static void run() throws Exception {
        check(org.blackhuhu.commandsystem.backend.ClientBackend.class.getMethod("getInstance").getReturnType()
                == ClientBackend.class, "客户端入口返回类型");
        check(org.blackhuhu.commandsystem.backend.ServerBackend.class.getMethod("getInstance").getReturnType()
                == ServerBackend.class, "服务端入口返回类型");
        check(client() == client() && server() == server(), "每端唯一");
        check(number(await(client().function(SYSTEM, "side")), "n") == 1 && number(call("side"), "n") == 1,
                "COMMON 实例跨端共享");
        var registry = server();
        registry.registerBackend("manual", Manual.class);
        var fire = Manual.class.getDeclaredMethod("fire", DataObject.class);
        registry.registerCommand("manual <id> info", "manual", fire);
        registry.registerCommand("manual fixed extra", "manual", fire);
        for (String method : new String[]{"invalid", "wrong"}) {
            try {
                registry.registerCommand("bad", "manual", Manual.class.getDeclaredMethod(method, DataObject.class));
                throw new AssertionError("接受了非法方法 " + method);
            } catch (IllegalArgumentException expected) {}
        }
        try {
            registry.registerCommand("manual <other:long> info", "manual", fire);
            throw new AssertionError("同形路径未冲突");
        } catch (IllegalArgumentException expected) {}
        check(Manual.constructed == 0, "登记阶段提前构造");
        check(text(call("manual fixed info"), "id").equals("fixed") && Manual.constructed == 1, "固定词走不通时回退");
        registry.registerBackend("retry", Retry.class);
        registry.registerCommand("retry", "retry", Retry.class.getDeclaredMethod("test", DataObject.class));
        try {
            call("retry");
            throw new AssertionError("首次初始化失败却执行了指令");
        } catch (java.util.concurrent.ExecutionException expected) {
            check(expected.getCause() instanceof IllegalStateException, "初始化错误没有传递");
        }
        check(call("retry").get("ok").isPresent() && Retry.constructed == 2, "失败后未重新构造");
        try {
            registry.release("retry");
            throw new AssertionError("保存失败被忽略");
        } catch (IllegalStateException expected) {}
        check(call("retry").get("ok").isPresent() && Retry.constructed == 2, "保存失败后丢失了原实例");
        Retry.saveFails = false;
        check(registry.release("retry"), "后续未能释放实例");
        System.out.println("BackendRegistrationCheck passed");
    }

    static void conflict() throws Exception {
        var rules = RegistryScan.rules();
        RegistryScan.scan(VersionRegistrationCheck.read(Conflict.class), Dist.CLIENT, "conflict", rules);
        try {
            RegistryScan.registerMembers(rules, Dist.CLIENT);
            throw new AssertionError("冲突未阻止装配");
        } catch (RuntimeException expected) {
            var message = expected.getCause().getMessage();
            check(message.contains("Conflict.other") && message.contains("Work.info"), "冲突未指明双方方法 " + message);
        }
    }
}
