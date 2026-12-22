package org.blackhuhu.commandsystem.module;

import org.blackhuhu.commandsystem.api.Context;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.module.ModuleHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.module.Module;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

/**
 * 一个节点只记录直属上级。调用由根进入，逐层取得句柄，异步工作结束后反向归还。
 * 同一棵树只在登记占用和尝试释放时持有树锁，业务调用在锁外执行。
 */
public abstract class ModuleChain {
    private final ModuleChain parent;
    private final ModuleHandle<?> handle;
    protected final Object treeLock;
    private int users;
    private boolean closed;

    protected ModuleChain(ModuleChain parent, ModuleHandle<?> handle) {
        this.parent = parent;
        this.handle = handle;
        treeLock = parent == null ? new Object() : parent.treeLock;
    }

    protected final void initialize(DataObject data) { handle.init(data); }
    protected final void initialize(Context context) { handle.init(context); }

    protected final <T> CompletionStage<T> invokeChain(Function<Module, CompletionStage<T>> operation) {
        return parent == null ? enter(operation) : parent.invokeChain(ignored -> enter(operation));
    }

    private <T> CompletionStage<T> enter(Function<Module, CompletionStage<T>> operation) {
        synchronized (treeLock) {
            if (closed) return CompletableFuture.failedFuture(new IllegalStateException("模块已关闭"));
            users++;
        }
        // 取消对外返回的阶段不会取消底层调用，也不能让父节点先于子节点释放。
        var result = new CompletableFuture<T>();
        handle.invoke(operation::apply).whenComplete((value, failure) -> {
            try {
                synchronized (treeLock) {
                    users--;
                    if (closed && users == 0) release();
                }
                if (failure == null) result.complete(value);
                else result.completeExceptionally(failure);
            } catch (Throwable error) {
                result.completeExceptionally(error);
            }
        });
        return result;
    }

    /** 只遍历已访问的节点。子类可以补充订阅等外部占用条件。 */
    protected Collection<? extends ModuleChain> children() { return List.of(); }
    protected boolean inUse() { return false; }
    protected void released() {}

    private boolean busy(boolean closing) {
        if (users != 0 || (!closing && inUse())) return true;
        for (ModuleChain child : children()) {
            if (child.busy(closing)) return true;
        }
        return false;
    }

    private boolean releaseTree() {
        for (ModuleChain child : children()) child.releaseTree();
        if (!handle.release()) return false;
        released();
        return true;
    }

    public final boolean release() {
        synchronized (treeLock) {
            return !busy(closed) && releaseTree();
        }
    }

    public final void close() {
        synchronized (treeLock) {
            closed = true;
            release();
        }
    }
}
