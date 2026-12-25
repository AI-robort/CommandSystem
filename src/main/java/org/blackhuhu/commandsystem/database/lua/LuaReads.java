package org.blackhuhu.commandsystem.database.lua;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;
import org.jetbrains.annotations.ApiStatus;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 一次求值的读取集合。只在提交期间传递订阅意图，之后由具体调用帧持有，不依赖执行线程。 */
@ApiStatus.Internal
public final class LuaReads {
    record Field(String path, String name) {
        ValueContainer value(Map<String, DataObject> pages) {
            var page = pages.get(path);
            return page == null ? null : page.get(name).orElse(null);
        }
    }

    static final class Request {
        final luaRef ref;
        final DirtyMarkTransfer mark;
        final Consumer<PermissionBridge> queries;
        UUID call;

        Request(luaRef ref, DirtyMarkTransfer mark, Consumer<PermissionBridge> queries) {
            this.ref = ref;
            this.mark = mark;
            this.queries = queries;
        }
    }
    private static final ThreadLocal<Request> ACTIVE = new ThreadLocal<>();

    /** 仅更新线程等待结果。更新被替换时只取消它自己提交的帧，不能取消玩家的其他调用。 */
    public static <T> T evaluate(luaRef ref, DirtyMarkTransfer mark, Supplier<CompletionStage<T>> submit)
            throws InterruptedException, ExecutionException {
        return run(new Request(ref, mark, null), submit);
    }

    /** 模板加载同时跟踪实际读取的私有字段和数据库桥。 */
    public static <T> T load(luaRef ref, DirtyMarkTransfer mark, Consumer<PermissionBridge> queries,
                             Supplier<CompletionStage<T>> submit)
            throws InterruptedException, ExecutionException {
        return run(new Request(ref, mark, queries), submit);
    }

    private static <T> T run(Request request, Supplier<CompletionStage<T>> submit)
            throws InterruptedException, ExecutionException {
        var previous = ACTIVE.get();
        CompletionStage<T> result;
        ACTIVE.set(request);
        try { result = submit.get(); }
        finally {
            if (previous == null) ACTIVE.remove();
            else ACTIVE.set(previous);
        }
        try {
            return result.toCompletableFuture().get();
        } catch (InterruptedException superseded) {
            if (request.call != null) request.ref.cancel(request.call);
            throw superseded;
        }
    }

    static Request current(luaRef ref, UUID id) {
        var request = ACTIVE.get();
        if (request == null || request.ref != ref || request.call != null) return null;
        request.call = id;
        return request;
    }

    private final DirtyMarkTransfer mark;
    private final boolean loading;
    private final Map<Field, ValueContainer> observed = new HashMap<>();

    LuaReads(DirtyMarkTransfer mark, boolean loading) {
        this.mark = mark;
        this.loading = loading;
    }

    DirtyMarkTransfer mark() { return mark; }

    void read(String path, String name, Map<String, DataObject> pages) {
        var key = new Field(path, name);
        // 缺失也是一次读取。若中途挂起并读到新值，仍须验证第一次读取的版本。
        if (!observed.containsKey(key)) observed.put(key, key.value(pages));
    }

    /** onload 等待宿主时可能分多次提交。自己写入的值成为新的基线，其他帧的改动仍会被检测。 */
    void checkpoint(Map<String, DataObject> writes, Map<String, DataObject> pages) {
        if (!loading) return;
        writes.forEach((path, patch) -> patch.values().keySet().forEach(name -> {
            var field = new Field(path, name);
            if (observed.containsKey(field)) observed.put(field, field.value(pages));
        }));
    }

    /** 与提交在同一账号许可内登记，补发求值期间的变更，避免订阅窗口丢通知。 */
    Runnable watch(Map<Field, ChangeSignal> readers, Map<String, DataObject> pages) {
        boolean changed = false;
        for (var entry : observed.entrySet()) {
            var key = entry.getKey();
            readers.computeIfAbsent(key, ignored -> new ChangeSignal()).watch(mark);
            changed |= key.value(pages) != entry.getValue();
        }
        return changed ? mark::markDirty : null;
    }
}
