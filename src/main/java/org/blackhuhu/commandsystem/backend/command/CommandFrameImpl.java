package org.blackhuhu.commandsystem.backend.command;

import org.blackhuhu.commandsystem.api.backend.CommandFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.CommandFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;

import static org.blackhuhu.commandsystem.backend.command.CommandResults.reject;

/** 一次调用一个帧。父方法结束后不再受理新申请，已经受理的子调用仍占用本次模块。 */
final class CommandFrameImpl implements CommandFrame {
    private RootCall root;
    private final CallIdentity identity;
    private final int id;
    private final int depth;
    private final CompletableFuture<DataObject> work = new CompletableFuture<>();
    private boolean sealed;
    private int children;
    private DataObject result;
    private Throwable failure;

    CommandFrameImpl(RootCall root, int id, int depth) {
        this.root = root;
        this.identity = root.identity();
        this.id = id;
        this.depth = depth;
    }

    @Override public CallIdentity getIdentity() { return identity; }

    @Override public CompletionStage<DataObject> call(String input) {
        return CommandScope.follow(call(input, () -> true));
    }

    CompletionStage<DataObject> call(String input, BooleanSupplier permitted) {
        RootCall current;
        synchronized (this) {
            if (sealed || !root.active()) return reject("FRAME_CLOSED");
            current = root;
            children++;
        }
        var child = new CompletableFuture<DataObject>();
        current.child(id, depth, input, child, permitted);
        child.whenComplete((data, error) -> {
            synchronized (this) { children--; }
            completeIfReady();
        });
        return child.minimalCompletionStage();
    }

    CompletionStage<DataObject> invoke(CommandFunction method, DataObject args) {
        try {
            method.function(this, args).whenComplete(this::seal);
        } catch (RuntimeException error) {
            seal(null, error);
        }
        return work;
    }

    private void seal(DataObject data, Throwable error) {
        synchronized (this) {
            sealed = true;
            root = null;
            result = data;
            failure = error != null || data != null ? error : new IllegalStateException("指令返回空结果");
        }
        completeIfReady();
    }

    private void completeIfReady() {
        synchronized (this) {
            if (!sealed || children != 0) return;
        }
        if (failure == null) work.complete(result);
        else work.completeExceptionally(failure);
    }
}
