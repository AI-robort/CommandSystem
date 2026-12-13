package org.blackhuhu.commandsystem.subsystem.backend.lua;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaInstance;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaValueTable;
import org.blackhuhu.commandsystem.subsystem.backend.command.CommandWatch;
import org.squiddev.cobalt.function.LuaFunction;

import java.lang.ref.WeakReference;

/** 一个脚本回调拥有一份标记。事件线程只投递通知，读取与回调都由所属执行器串行安排。 */
final class LuaListener {
    private final LuaSession session;
    private final LuaValueTable node;
    final LuaInstance.Version version;
    private final LuaHostFunction host;
    private final DirtyMarkTransfer mark;
    private final Runnable invalidated = this::invalidate;
    private volatile Object[] data;
    private volatile LuaFunction callback;
    private volatile CommandWatch commands;
    private volatile boolean cancelled;
    private boolean closed, registered, last;
    private volatile boolean busy;

    LuaListener(LuaCall caller, LuaHostFunction host, Object[] data, LuaFunction callback, boolean watch) {
        this.session = caller.session;
        this.node = caller.currentValueTable();
        this.version = caller.rootVersion();
        this.host = host;
        this.data = data;
        this.callback = callback;
        this.mark = watch ? new DirtyMarkTransfer(() -> session.module.executor().post(this::requestRefresh)) : null;
    }

    void start(LuaCall call) {
        if (!active()) throw new IllegalStateException("监听来源已失效");
        session.listeners.add(this);
        read(call);
    }

    boolean active() { return !cancelled && session.acceptsListener(version); }
    LuaFunction captured() { return callback; }
    LuaFunction function() {
        var function = callback;
        if (function == null) throw new IllegalStateException("监听已取消");
        return function;
    }

    void bind(CommandWatch source, DirtyMarkTransfer dirty) {
        if (dirty != mark || commands != null && source != commands) throw new IllegalStateException("指令来源不一致");
        commands = source;
        if (cancelled) {
            commands.unwatch(mark);
            throw new IllegalStateException("监听已取消");
        }
    }

    // 串行队列只合并通知。真正的刷新使用原会话的工作帧，继承 Ref 路由和调用身份。
    private void requestRefresh() {
        if (!active()) { stop(); return; }
        if (busy || mark == null || !mark.isDirty()) return;
        busy = true;
        try {
            session.module.executor().submit(new LuaCall(session, node, null, this, null));
        } catch (RuntimeException rejected) {
            stop();
            if (session.live()) System.getLogger(LuaListener.class.getName()).log(
                    System.Logger.Level.WARNING, "无法提交 Lua 监听刷新", rejected);
        }
    }

    void refresh(LuaCall call) {
        mark.markClean();
        read(call);
    }

    private void read(LuaCall call) {
        busy = true;
        var weak = new WeakReference<>(this);
        call.reading = this;
        try {
            var receipt = host.read(session, call.callId(), data, mark, this);
            observeClose();
            receipt.whenComplete((value, failure) -> {
                LuaListener listener = weak.get();
                if (listener != null) listener.deliver(new LuaReply(value, failure));
            });
        } catch (RuntimeException error) {
            deliver(new LuaReply(null, error));
        } finally {
            call.reading = null;
        }
    }

    private void observeClose() {
        if (commands != null && !registered && commands.registered(mark)) {
            registered = true;
            commands.onClose(mark, invalidated);
        }
    }

    private void deliver(LuaReply reply) {
        session.module.executor().post(() -> {
            if (!active()) { stop(); return; }
            last = mark == null;
            if (commands != null) {
                // GUI 转发可能到主线程才登记，此时才能识别在途被撤销的首次读取。
                if (commands.invalidated(mark)) { stop(); return; }
                observeClose();
                // 临时读取失败也是一条回执。只要原订阅仍有效，下一次置脏仍可恢复。
                last = !commands.watching(mark);
            }
            if (!active()) { stop(); return; }
            try {
                session.callback(this, node, reply);
            } catch (RuntimeException rejected) {
                stop();
                if (session.live()) System.getLogger(LuaListener.class.getName()).log(
                        System.Logger.Level.WARNING, "无法提交 Lua 回调帧", rejected);
            }
        });
    }

    // 同一订阅至多一条回执在途。等待期间发生的变化在本帧结束后补读。
    void completed() {
        busy = false;
        if (last || !active()) stop();
        else requestRefresh();
    }

    private void invalidate() {
        if (cancelled) return;
        cancelled = true;
        session.module.executor().post(this::stop);
    }

    synchronized void stop() {
        if (closed) return;
        cancelled = true;
        closed = true;
        session.listeners.remove(this);
        session.module.executor().cancelDelays(this);
        callback = null;
        data = null;
        if (commands != null) commands.unwatch(mark);
    }
}
