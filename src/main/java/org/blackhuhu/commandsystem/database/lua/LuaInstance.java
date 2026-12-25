package org.blackhuhu.commandsystem.database.lua;

import org.blackhuhu.commandsystem.api.subsystem.lua.LuaFrame;
import org.blackhuhu.commandsystem.api.subsystem.lua.LuaSlice;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.backend.command.CommandScope;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.subsystem.lua.LuaCodeLibrary;
import org.blackhuhu.commandsystem.subsystem.lua.LuaCodeLibrary.Program;
import org.blackhuhu.commandsystem.subsystem.lua.LuaDatabaseHost;
import org.blackhuhu.commandsystem.subsystem.lua.LuaScheduler;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static org.blackhuhu.commandsystem.backend.command.CommandScope.follow;

/** 一个账号内的实例。所有修改由所属账号串行提交，等待结果和通知调用方时不持有账号许可。 */
final class LuaInstance {
    final String id;
    final String path;
    final luaRef.Creation creation;
    final Map<UUID, LuaCall> calls = new LinkedHashMap<>();
    final ChangeSignal updates = new ChangeSignal();
    private final LuaAccount account;
    private final LuaScheduler.Lane lane;
    // 发布后不再就地修改。根字段仍用原存档键 values，依赖页按规范化路径各自保存。
    private Map<String, DataObject> fields = Map.of();
    private final Map<LuaReads.Field, ChangeSignal> readers = new HashMap<>();
    private final Map<AccountTable, View> views = new WeakHashMap<>();
    volatile boolean destroyed;

    LuaInstance(LuaAccount account, String id, String path, luaRef.Creation creation) {
        this.account = account;
        this.lane = account.newLane();
        this.id = id;
        this.path = path;
        this.creation = creation;
    }

    static LuaInstance restore(LuaAccount account, String id, DataObject data) {
        if (!id.equals(LuaData.text(data, "luaID"))) throw new IllegalArgumentException("Lua 存档标识不一致");
        var instance = new LuaInstance(account, id, LuaData.text(data, "path"),
                luaRef.Creation.valueOf(LuaData.text(data, "creation")));
        var fields = new LinkedHashMap<String, DataObject>();
        data.get("pages").ifPresent(pages -> pages.toJava(DataObject.class).values().forEach((key, value) ->
                fields.put(key, value.toJava(DataObject.class))));
        fields.put(instance.path, LuaData.child(data, "values"));
        instance.fields = Map.copyOf(fields);
        for (var field : LuaData.values(LuaData.child(data, "frames"))) {
            var call = LuaCall.restore(field.toJava(DataObject.class));
            if (instance.calls.putIfAbsent(call.id, call) != null) throw new IllegalArgumentException("重复的 Lua 帧");
        }
        if (instance.calls.isEmpty()) throw new IllegalArgumentException("空闲 Ref 不应有恢复记录");
        return instance;
    }

    boolean hasRecoverableCalls() {
        return calls.values().stream().anyMatch(LuaCall::recoverable);
    }

    DataObject snapshot() {
        var pages = new LinkedHashMap<>(fields);
        var root = pages.remove(path);
        var data = LuaData.object(Map.of("luaID", id, "path", path, "creation", creation.name(),
                "values", root == null ? LuaData.object(Map.of()) : root,
                "frames", LuaData.positions(calls.values().stream().filter(LuaCall::recoverable)
                        .map(LuaCall::snapshot).toList())));
        if (!pages.isEmpty()) data.put("pages", LuaData.object(pages));
        return data;
    }

    /** 一次校验所有待恢复帧，授权提交后再补页。旧帧和正在刷新的新调用都不换页。 */
    Runnable prepareRestore(Program next) {
        var pages = new LinkedHashMap<LuaCall, LuaCodeLibrary.Page>();
        for (var call : calls.values())
            if (account.recoveryReady && call.needsRestore()) pages.put(call, next.root().resolve(call.imports));
        return () -> pages.forEach((call, page) -> {
            call.page = page;
            enqueue(call);
        });
    }

    View view(AccountTable issuer, BooleanSupplier access) {
        return views.computeIfAbsent(issuer, key -> new View(key, access));
    }

    /** 同一签发者的兼容页面才能交接私有值。已发布的字段表按写入替换，旧帧仍持有原表。 */
    boolean owns(AccountTable issuer, luaRef previous, String address) {
        return !destroyed && path.equals(address) && views.get(issuer) == previous;
    }

    void inherit(LuaInstance previous) { fields = previous.fields; }

    boolean needsRefresh(AccountTable issuer) {
        var view = views.get(issuer);
        return view != null && view.program != null && !view.program.current().getAsBoolean()
                && view.access.getAsBoolean();
    }

    private void enqueue(LuaCall call) {
        if (call.job != null || call.page == null) return;
        call.job = lane.submit(call.commands, () -> prepare(call), (result, failure) -> finish(call, result, failure));
    }

    /** 只在短事务里取快照。编译、顶层初始化、宿主回调和实际执行都不占用账号许可。 */
    private LuaSlice prepare(LuaCall call) {
        var snapshot = account.locked(() -> {
            if (destroyed || calls.get(call.id) != call) throw new CancellationException();
            if (!call.started) {
                call.started = true;
                account.changed(this);
            }
            return fields;
        });
        return call.prepare(account.environment, snapshot);
    }

    /** 调度器仍独占本 Ref。失败时丢弃未提交的工作副本，取消、换入口和销毁优先于迟到结果。 */
    private Runnable finish(LuaCall call, List<ValueContainer> result, Throwable failure) {
        var writes = failure == null ? call.changes() : Map.<String, DataObject>of();
        boolean done = failure != null || result != null;
        if (!done && writes.isEmpty()) return null;
        return account.checkpoint(() -> {
            if (destroyed || calls.get(call.id) != call) return null;
            var old = fields;
            if (!writes.isEmpty()) fields = LuaData.merge(fields, call.fields, writes);
            if (done) calls.remove(call.id);
            try {
                account.changed(this);
            } catch (RuntimeException error) {
                fields = old;
                if (failure == null) {
                    if (done) calls.put(call.id, call);
                    throw error;
                }
                failure.addSuppressed(error);
                account.retain(this);
            }
            var marks = new ArrayList<Runnable>();
            if (!readers.isEmpty()) writes.forEach((page, patch) -> patch.values().keySet().forEach(name -> {
                var signal = readers.get(new LuaReads.Field(page, name));
                if (signal != null) marks.add(signal.advance());
            }));
            if (call.reads != null && done) {
                var notify = call.reads.watch(readers, old);
                if (notify != null) marks.add(notify);
            } else if (call.reads != null) {
                call.reads.checkpoint(writes, fields);
            }
            return () -> {
                marks.forEach(Runnable::run);
                updates.changed();
                if (failure != null) call.result.completeExceptionally(failure);
                else if (done) call.result.complete(result);
            };
        });
    }

    CompletionStage<Void> stop() { return lane.stop(); }

    Runnable retire(String reason) {
        destroyed = true;
        lane.stop();
        var pending = List.copyOf(calls.values());
        pending.forEach(LuaCall::cancelSlice);
        var marks = readers.values().stream().map(ChangeSignal::advance).toList();
        calls.clear();
        readers.clear();
        fields = Map.of();
        for (var view : views.values()) {
            view.functions.close();
            view.waiting.clear();
            view.program = null;
        }
        views.clear();
        return () -> {
            updates.changed();
            marks.forEach(Runnable::run);
            for (var frame : pending) frame.result.completeExceptionally(new IllegalStateException(reason));
        };
    }

    final class View implements luaRef {
        // 不通过 WeakHashMap 的值反向保活旧账号授权。每个绑定分别复核新增的文件依赖。
        private final WeakReference<AccountTable> issuer;
        private final BooleanSupplier access;
        private final CommandScope signer;
        final PrivateFunctions functions;
        private final Map<DirtyMarkTransfer, DirtyMarkTransfer.Link> listeners = new WeakHashMap<>();
        private final List<UUID> waiting = new ArrayList<>();
        Program program;

        View(AccountTable issuer, BooleanSupplier access) {
            this.issuer = new WeakReference<>(issuer);
            this.access = access;
            signer = account.signer(issuer);
            functions = account.newFunctions(() -> !isDestroyed());
        }

        private void check() {
            if (!access.getAsBoolean()) throw new IllegalStateException("Lua 授权已失效");
            if (destroyed) throw new IllegalStateException("luaRef已销毁");
        }

        private <T> T use(Supplier<T> action) {
            return account.locked(() -> {
                check();
                return action.get();
            });
        }

        @Override public String getLuaID() { return id; }
        @Override public String getPath() { return path; }
        @Override public String getCreation() { return creation.name(); }
        @Override public boolean isDestroyed() { return destroyed || !access.getAsBoolean() || !account.live(); }

        @Override public CompletionStage<List<ValueContainer>> call(String function, List<ValueContainer> args) {
            return call(List.of(), function, args);
        }

        @Override public CompletionStage<List<ValueContainer>> call(List<String> imports, String function, List<ValueContainer> args) {
            try {
                check();
                // 在账号许可外复制参数，避免宿主代码重入时阻塞本账号。
                var call = new LuaCall(imports, function, args);
                var request = LuaReads.current(this, call.id);
                var observer = request == null ? null : request.mark;
                BooleanSupplier live = () -> call.active() && !destroyed && account.live() && access.getAsBoolean();
                call.commands = signer.script(live);
                call.hosts = LuaDatabaseHost.bind(functions, issuer, live, request == null ? null : request.queries);
                boolean first = use(() -> {
                    if (observer != null) {
                        var link = listeners.computeIfAbsent(observer, target -> new DirtyMarkTransfer.Link(target, access));
                        link.activate();
                        call.reads = new LuaReads(link.source(), request.queries != null);
                    }
                    if (!program.current().getAsBoolean()) {
                        // 立即按调用顺序登记，先不保存。只有首帧发起读取，其他帧共用这次刷新。
                        calls.put(call.id, call);
                        waiting.add(call.id);
                        account.retain(LuaInstance.this);
                        return waiting.size() == 1;
                    }
                    call.page = program.root().resolve(call.imports);
                    calls.put(call.id, call);
                    try {
                        account.changed(LuaInstance.this);
                        enqueue(call);
                    } catch (RuntimeException failure) {
                        calls.remove(call.id);
                        throw failure;
                    }
                    return false;
                });
                if (first) refresh(true);
                updates.changed();
                return follow(call.result.minimalCompletionStage());
            } catch (RuntimeException failure) {
                return follow(CompletableFuture.failedStage(failure));
            }
        }

        /** 在账号许可外用原绑定读取文件网。读取期间又发生修改时允许重新取得一次完整版本。 */
        private void refresh(boolean retry) {
            CompletionStage<Program> load;
            try {
                check();
                var signed = issuer.get();
                if (signed == null) throw new IllegalStateException("Lua 授权已失效");
                load = account.load(signed, path);
            } catch (RuntimeException failure) {
                load = CompletableFuture.failedStage(failure);
            }
            load.whenComplete((next, error) -> account.finishRefresh(() ->
                    bindWaiting(next, LuaStorage.cause(error), retry)));
        }

        /** 只处理仍在等待的帧，返回的重试或通知在账号许可外执行。 */
        private Runnable bindWaiting(Program next, Throwable error, boolean retry) {
            var batch = waiting.stream().map(calls::get).filter(Objects::nonNull).toList();
            if (batch.isEmpty()) {
                waiting.clear();
                return null;
            }
            if (!access.getAsBoolean()) error = new IllegalStateException("Lua 授权已失效");
            else if (error == null && !next.current().getAsBoolean()) error = new LuaCodeLibrary.Failure("REAPPLY", path);
            if (retry && error instanceof LuaCodeLibrary.Failure stale && "REAPPLY".equals(stale.code))
                return () -> refresh(false);
            waiting.clear();
            var failures = new LinkedHashMap<LuaCall, Throwable>();
            if (error == null) {
                try { bindPages(next, batch, failures); }
                catch (RuntimeException failure) { error = failure; }
            }
            if (error != null) {
                for (var call : batch) {
                    calls.remove(call.id);
                    failures.putIfAbsent(call, error);
                }
            }
            if (failures.size() == batch.size()) account.retain(LuaInstance.this);
            return () -> {
                updates.changed();
                failures.forEach((call, problem) -> call.result.completeExceptionally(problem));
            };
        }

        private void bindPages(Program next, List<LuaCall> batch, Map<LuaCall, Throwable> failures) {
            for (var call : batch) {
                try {
                    call.page = next.root().resolve(call.imports);
                } catch (LuaCodeLibrary.Failure invalid) {
                    calls.remove(call.id);
                    failures.put(call, invalid);
                }
            }
            if (failures.size() < batch.size()) {
                account.changed(LuaInstance.this);
                for (var call : batch) if (call.page != null) enqueue(call);
            }
            program = next;
        }

        @Override public List<LuaFrame> getFrames() {
            if (isDestroyed()) return List.of();
            return account.locked(() -> destroyed || !access.getAsBoolean() ? List.of()
                    : calls.values().stream().map(call -> call.view(this)).toList());
        }

        @Override public CompletionStage<Boolean> cancel(UUID callId) {
            try {
                var removed = account.locked(() -> {
                    if (destroyed) return null;
                    check();
                    var call = calls.remove(Objects.requireNonNull(callId));
                    if (call != null) {
                        try {
                            if (call.recoverable()) account.changed(LuaInstance.this);
                            else account.retain(LuaInstance.this);
                            call.cancelSlice();
                        } catch (RuntimeException failure) {
                            calls.put(call.id, call);
                            throw failure;
                        }
                    }
                    return call;
                });
                if (removed != null) {
                    updates.changed();
                    removed.result.completeExceptionally(new CancellationException("Lua 调用已取消 " + callId));
                }
                return follow(CompletableFuture.completedStage(removed != null));
            } catch (RuntimeException failure) {
                return follow(CompletableFuture.failedStage(failure));
            }
        }

        @Override public CompletionStage<Optional<ValueContainer>> get(String key) { return get(key, null); }

        @Override public CompletionStage<Optional<ValueContainer>> get(String key, DirtyMarkTransfer dirty) {
            try {
                return follow(CompletableFuture.completedStage(use(() -> {
                    if (key.isEmpty()) throw new IllegalArgumentException("私有数据键为空");
                    if (dirty != null) {
                        var link = listeners.computeIfAbsent(dirty, target -> new DirtyMarkTransfer.Link(target, access));
                        readers.computeIfAbsent(new LuaReads.Field(path, key), ignored -> new ChangeSignal()).watch(link.source());
                        link.activate();
                    }
                    var root = fields.get(path);
                    var value = root == null ? null : root.get(key).orElse(null);
                    return value == null ? Optional.empty() : LuaData.object(Map.of(key, value)).copy().get(key);
                })));
            } catch (RuntimeException failure) {
                return follow(CompletableFuture.failedStage(failure));
            }
        }

        @Override public CompletionStage<Void> put(String key, DataObject value) {
            try {
                check();
                if (key.isEmpty()) throw new IllegalArgumentException("私有数据键为空");
                // 连同外层键一起进入协议，取得具备 OBJECT 类型的独立子值，避免把原始 Java 引用交给读者。
                var next = LuaData.copy(LuaData.object(Map.of(key, Objects.requireNonNull(value))));
                var notification = use(() -> {
                    var previous = fields;
                    fields = LuaData.merge(previous, previous, Map.of(path, next));
                    try {
                        if (hasRecoverableCalls()) account.changed(LuaInstance.this);
                    } catch (RuntimeException failure) {
                        fields = previous;
                        throw failure;
                    }
                    var signal = readers.get(new LuaReads.Field(path, key));
                    return signal == null ? null : signal.advance();
                });
                if (notification != null) notification.run();
                updates.changed();
                return follow(CompletableFuture.completedStage(null));
            } catch (RuntimeException failure) {
                return follow(CompletableFuture.failedStage(failure));
            }
        }

        @Override public CompletionStage<Void> destroy() {
            try {
                var notify = account.locked(() -> {
                    if (destroyed) return null;
                    check();
                    account.destroy(LuaInstance.this);
                    return retire("luaRef已销毁");
                });
                if (notify != null) notify.run();
                return follow(CompletableFuture.completedStage(null));
            } catch (RuntimeException failure) {
                return follow(CompletableFuture.failedStage(failure));
            }
        }
    }
}
