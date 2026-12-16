package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.sub_system.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.sub_system.file_web.FileWebReader;
import org.blackhuhu.commandsystem.api.sub_system.file_web.WebNode;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_file.LuaFileDetail.Source;
import org.blackhuhu.commandsystem.subsystem.backend.build_config.BuildSession;

import java.util.concurrent.*;

/** 单个项目或已绑定账号的静态 Lua 文件。文件网按来源复用，执行期的 Ref 独立持有自己的监听。 */
final class LuaBuild implements AutoCloseable {
    private final BuildSession owner;
    private final FileWebReader web;
    private Root active;
    private long revision;
    private boolean closed;

    LuaBuild(BuildSession owner) {
        this.owner = owner;
        web = owner.database().get(FileWeb.KEY, FileWebReader.class).orElseThrow();
    }

    synchronized CompletionStage<Void> load(String path) {
        if (closed) return CompletableFuture.failedFuture(new CancellationException());
        var next = new Root(++revision);
        return web.retainRoot(path, Source.class, next.dirty).thenAccept(node -> {
            synchronized (this) {
                next.node = node;
                if (!next.live()) {
                    next.release();
                    throw new CancellationException();
                }
                if (active != null) active.release();
                active = next;
                if (!owner.database().markCleanIfCurrent(next.dirty)) next.schedule();
            }
        });
    }

    private final class Root {
        final long id;
        final DirtyMarkTransfer dirty = new DirtyMarkTransfer(this::schedule);
        WebNode<Source> node;
        boolean reading;

        Root(long id) { this.id = id; }
        boolean live() { return !closed && revision == id && owner.live(); }
        void schedule() {
            CompletableFuture.runAsync(this::refresh);
        }
        void refresh() {
            synchronized (LuaBuild.this) {
                if (!live() || active != this || reading || !dirty.isDirty()) return;
                reading = true;
            }
            web.read(node, dirty).whenComplete((value, failure) -> {
                synchronized (LuaBuild.this) {
                    reading = false;
                    if (!live() || active != this) return;
                    if (failure != null || !owner.database().markCleanIfCurrent(dirty)) {
                        CompletableFuture.delayedExecutor(failure == null ? 0 : 2, TimeUnit.SECONDS).execute(this::refresh);
                    }
                }
            });
        }
        void release() {
            try { web.releaseRoot(node, dirty); }
            catch (IllegalStateException | SecurityException expired) { /* 来源已撤销 */ }
        }
    }

    @Override public synchronized void close() {
        closed = true;
        if (active != null) active.release();
        active = null;
    }
}
