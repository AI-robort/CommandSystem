package org.blackhuhu.commandsystem.api;

import org.blackhuhu.commandsystem.api.backend.CommandFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterBackend;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterCommand;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.CommandFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;

import static org.blackhuhu.commandsystem.api.BackendCommandCheck.*;

final class BackendFrameCheck {
    private static CommandFunction probe;

    @Version("1") @RegisterBackend(key = "actions", side = Side.SERVER)
    static final class Actions extends BackendCommandCheck.Module {
        @RegisterCommand(template = "run", side = Side.SERVER)
        CompletionStage<DataObject> run(CommandFrame frame, DataObject args) { return probe.function(frame, args); }

        @RegisterCommand(template = "recurse <n:long>", side = Side.SERVER)
        CompletionStage<DataObject> recurse(CommandFrame frame, DataObject args) {
            long n = number(args, "n");
            return n == 0 ? done(args) : frame.call("recurse " + (n - 1));
        }
    }

    static void run() throws Exception {
        check(number(call("recurse 32"), "n") == 0, "深度 32");
        expect(server().function(SYSTEM, "recurse 33"), "DEPTH_LIMIT");
        var reference = new AtomicReference<CommandFrame>();
        probe = (frame, args) -> {
            if (reference.compareAndSet(null, frame)) return frame.call("run");
            check(frame != reference.get() && frame.getIdentity() == reference.get().getIdentity()
                    && frame.getIdentity() instanceof CallIdentity.SystemIdentity, "子帧或原始身份错误");
            return done(args);
        };
        call("run");
        expect(reference.get().call("run"), "FRAME_CLOSED");
        expect(server().function(reference.get().getIdentity(), "unit set"), "FORBIDDEN");
        probe = (frame, args) -> server().function(SYSTEM, "run");
        expect(server().function(SYSTEM, "run"), "FORBIDDEN");

        probe = (frame, args) -> {
            for (int i = 0; i < 1024; i++) {
                var reply = frame.call("unit set").toCompletableFuture().getNow(null);
                check(reply != null && reply.get("name").isPresent(), "第 " + (i + 1) + " 次被提前拒绝");
            }
            return frame.call("unit set");
        };
        expect(server().function(SYSTEM, "run"), "CALL_LIMIT");
        expect(server().function(SYSTEM, "run"), "CALL_LIMIT");

        var gate = new CompletableFuture<DataObject>();
        probe = (frame, args) -> gate;
        var waiting = server().function(SYSTEM, "run").toCompletableFuture();
        check(waiting.cancel(false) && !server().release("actions"), "取消等待不应提前释放模块");
        gate.complete(object("ok", true));
        check(server().release("actions"), "实际工作结束后应允许释放");

        var held = new CompletableFuture<DataObject>();
        var parent = new AtomicReference<CommandFrame>();
        probe = (frame, args) -> {
            if (!parent.compareAndSet(null, frame)) return held;
            frame.call("run");
            return done(args);
        };
        var result = server().function(SYSTEM, "run");
        check(!result.toCompletableFuture().isDone() && !server().release("actions"), "父帧提前结束");
        expect(parent.get().call("run"), "FRAME_CLOSED");
        held.complete(object("ok", true));
        await(result);
        System.out.println("BackendFrameCheck passed");
    }
}
