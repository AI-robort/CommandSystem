package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.sub_system.file_web.WebNode;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_file.LuaFileDetail.Source;

import java.util.concurrent.*;

/** 每个 Ref 独立持有一次根。读取和编译均异步，游戏线程只检查通知和重试时间。 */
final class LuaFileWatch implements AutoCloseable {
    private final LuaFileRuntime runtime;
    final DirtyMarkTransfer dirty;
    final WebNode<Source> root;
    private volatile boolean busy, closed;
    private long attempted = -1;
    private int retry;

    LuaFileWatch(LuaFileRuntime runtime, DirtyMarkTransfer dirty, WebNode<Source> root) {
        this.runtime = runtime;
        this.dirty = dirty;
        this.root = root;
    }

    boolean current() {
        if (closed) return false;
        try {
            return runtime.web.getNode(root.path()).orElse(null) == root;
        } catch (IllegalStateException | SecurityException expired) {
            return false;
        }
    }

    synchronized void poll(LuaFileRef ref) {
        if (closed || busy || !dirty.isDirty()) return;
        if (!current()) { ref.destroy(); return; }
        long generation = DirtyMarkTransfer.Link.generation(dirty);
        // 失败时不置净。未能读到的新依赖可能没有监听，低频重试以便补文件后也能恢复。
        if (attempted == generation && (retry < 0 || --retry > 0)) return;
        attempted = generation;
        busy = true;
        try {
            runtime.web.read(root, dirty).whenComplete((snapshot, readError) -> {
                if (readError != null) {
                    failed(ref, readError, 20);
                    return;
                }
                runtime.executor().atBoundary(runtime, () -> {
                    if (closed || ref.isClosing() || ref.isClosed() || ref.isDestroyed()) return null;
                    runtime.apply(this, ref);
                    return null;
                }).whenComplete((ignored, error) -> {
                    if (error != null) failed(ref, error, error instanceof CancellationException ? 1 : -1);
                    else busy = false;
                });
            });
        } catch (RuntimeException error) { failed(ref, error, 20); }
    }

    private void failed(LuaFileRef ref, Throwable error, int ticks) {
        if (error instanceof CompletionException && error.getCause() != null) error = error.getCause();
        if (!closed) ref.failure = error;
        retry = ticks;
        busy = false;
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        try { runtime.web.releaseRoot(root, dirty); }
        catch (SecurityException | IllegalStateException expired) {
            // 切换账号或包后文件网已经撤销旧绑定。
        }
    }
}
