package org.blackhuhu.commandsystem.subsystem.backend.command;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.bridge.DataHandle;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** 一次查询固定原入口和调用来源。数据源只看到可撤销的本地标记。 */
final class CommandSubscription {
    final List<String> words;
    final CommandTarget target;
    final RenderContext context;
    final Side caller;
    final ServerDatabaseRegistry database;
    final DirtyMarkTransfer.Link link;
    private final List<WeakReference<Runnable>> callbacks = new ArrayList<>();
    private final CompletableFuture<DataObject> cancelled = new CompletableFuture<>();
    // 查询成功后保留本轮新签发的句柄，让弱监听存活到替换或退订。
    private List<DataHandle> handles = List.of();
    private volatile boolean closed;
    private CommandLink remote;

    synchronized boolean attach(CommandLink link) {
        if (closed || remote != null && remote != link) return false;
        remote = link;
        return true;
    }
    private volatile boolean active;

    CommandSubscription(List<String> words, CommandTarget target, RenderContext context, Side caller,
                        ServerDatabaseRegistry database, DirtyMarkTransfer dirty) {
        this.words = words;
        this.target = target;
        this.context = context;
        this.caller = caller;
        this.database = database;
        link = new DirtyMarkTransfer.Link(dirty, this::live);
    }

    boolean live() {
        if (closed) return false;
        try {
            // 原权限视图带有绑定代次。切出再切回同一账号也不能继续使用旧订阅。
            if (database != null) database.account();
            if (context == null || context.isOpen()) return true;
        } catch (SecurityException | IllegalStateException expired) {
            // 账号已切换或数据库已关闭。
        }
        close();
        return false;
    }

    synchronized void replaceHandles(List<DataHandle> next) {
        handles.forEach(DataHandle::close);
        if (closed) next.forEach(DataHandle::close);
        handles = closed ? List.of() : next;
    }

    void refreshExpiredHandles() {
        synchronized (this) {
            if (!active || closed || handles.stream().noneMatch(DataHandle::isClosed)) return;
            replaceHandles(List.of());
        }
        link.source().markDirty();
    }

    void activate() {
        active = true;
        link.activate();
    }

    boolean watching() {
        return active && live();
    }

    /** 只终止通知方的等待，已经开始的业务仍按模块生命周期正常收尾。 */
    CompletionStage<DataObject> untilClosed(CompletionStage<DataObject> reply) {
        return reply.applyToEither(cancelled, value -> value);
    }

    void onClose(Runnable callback) {
        synchronized (this) {
            if (!closed) {
                callbacks.add(new WeakReference<>(callback));
                return;
            }
        }
        notifyClosed(callback);
    }

    void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
            replaceHandles(List.of());
        }
        if (remote != null) remote.unwatch(link.source());
        for (var ref : callbacks) {
            Runnable callback = ref.get();
            if (callback != null) notifyClosed(callback);
        }
        callbacks.clear();
        cancelled.complete(null);
    }

    static void notifyClosed(Runnable callback) {
        try {
            callback.run();
        } catch (RuntimeException failure) {
            System.getLogger(CommandSubscription.class.getName()).log(System.Logger.Level.WARNING, "指令监听关闭通知失败", failure);
        }
    }
}
