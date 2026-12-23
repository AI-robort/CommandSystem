package org.blackhuhu.commandsystem.database.lua;

import org.blackhuhu.commandsystem.api.subsystem.lua.LuaFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.subsystem.lua.LuaCodeLibrary.Program;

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

/** 一个账号内的实例。所有修改由所属账号串行提交，等待结果和通知调用方时不持有账号许可。 */
final class LuaInstance {
    final String id;
    final String path;
    final luaRef.Creation creation;
    final Map<UUID, LuaCall> calls = new LinkedHashMap<>();
    final ChangeSignal updates = new ChangeSignal();
    private final LuaAccount account;
    private final Map<String, DataObject> values = new LinkedHashMap<>();
    private final Map<String, ChangeSignal> readers = new HashMap<>();
    private final Map<AccountTable, View> views = new WeakHashMap<>();
    private Program program;
    volatile boolean destroyed;

    LuaInstance(LuaAccount account, String id, String path, luaRef.Creation creation) {
        this.account = account;
        this.id = id;
        this.path = path;
        this.creation = creation;
    }

    static LuaInstance restore(LuaAccount account, String id, DataObject data) {
        if (!id.equals(LuaData.text(data, "luaID"))) throw new IllegalArgumentException("Lua 存档标识不一致");
        var instance = new LuaInstance(account, id, LuaData.text(data, "path"),
                luaRef.Creation.valueOf(LuaData.text(data, "creation")));
        LuaData.child(data, "values").values().forEach((key, field) ->
                instance.values.put(key, field.toJava(DataObject.class)));
        for (var field : LuaData.values(LuaData.child(data, "frames"))) {
            var call = LuaCall.restore(field.toJava(DataObject.class));
            if (instance.calls.putIfAbsent(call.id, call) != null) throw new IllegalArgumentException("重复的 Lua 帧");
        }
        if (instance.calls.isEmpty()) throw new IllegalArgumentException("空闲 Ref 不应有恢复记录");
        return instance;
    }

    DataObject snapshot() {
        return LuaData.object(Map.of("luaID", id, "path", path, "creation", creation.name(),
                "values", LuaData.object(values),
                "frames", LuaData.positions(calls.values().stream().map(LuaCall::snapshot).toList())));
    }

    void validate(Program next) {
        for (var call : calls.values()) if (call.page == null) next.root().resolve(call.imports);
    }

    void attach(Program next) {
        validate(next);
        // 只给恢复的帧补代码页。热更新前已经创建的调用保留原来的整份代码版本。
        for (var call : calls.values()) if (call.page == null) call.page = next.root().resolve(call.imports);
        program = next;
    }

    luaRef view(AccountTable issuer, BooleanSupplier access) {
        return views.computeIfAbsent(issuer, ignored -> new View(access));
    }

    Runnable retire(String reason) {
        destroyed = true;
        var pending = List.copyOf(calls.values());
        var marks = readers.values().stream().map(ChangeSignal::advance).toList();
        calls.clear();
        readers.clear();
        values.clear();
        views.clear();
        program = null;
        return () -> {
            updates.changed();
            marks.forEach(Runnable::run);
            for (var frame : pending) frame.result.completeExceptionally(new IllegalStateException(reason));
        };
    }

    private final class View implements luaRef {
        private final BooleanSupplier access;
        private final Map<DirtyMarkTransfer, DirtyMarkTransfer.Link> listeners = new WeakHashMap<>();

        View(BooleanSupplier access) { this.access = access; }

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
                use(() -> {
                    call.page = program.root().resolve(call.imports);
                    calls.put(call.id, call);
                    try { account.changed(LuaInstance.this); }
                    catch (RuntimeException failure) {
                        calls.remove(call.id);
                        throw failure;
                    }
                    return null;
                });
                updates.changed();
                return call.result.minimalCompletionStage();
            } catch (RuntimeException failure) {
                return CompletableFuture.failedStage(failure);
            }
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
                        try { account.changed(LuaInstance.this); }
                        catch (RuntimeException failure) {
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
                return CompletableFuture.completedStage(removed != null);
            } catch (RuntimeException failure) {
                return CompletableFuture.failedStage(failure);
            }
        }

        @Override public CompletionStage<Optional<ValueContainer>> get(String key) { return get(key, null); }

        @Override public CompletionStage<Optional<ValueContainer>> get(String key, DirtyMarkTransfer dirty) {
            try {
                return CompletableFuture.completedStage(use(() -> {
                    if (key.isEmpty()) throw new IllegalArgumentException("私有数据键为空");
                    if (dirty != null) {
                        var link = listeners.computeIfAbsent(dirty, target -> new DirtyMarkTransfer.Link(target, access));
                        readers.computeIfAbsent(key, ignored -> new ChangeSignal()).watch(link.source());
                        link.activate();
                    }
                    var value = values.get(key);
                    return value == null ? Optional.empty() : LuaData.object(Map.of(key, value.copy())).get(key);
                }));
            } catch (RuntimeException failure) {
                return CompletableFuture.failedStage(failure);
            }
        }

        @Override public CompletionStage<Void> put(String key, DataObject value) {
            try {
                check();
                if (key.isEmpty()) throw new IllegalArgumentException("私有数据键为空");
                var next = LuaData.copy(Objects.requireNonNull(value));
                var notification = use(() -> {
                    var previous = values.put(key, next);
                    try {
                        if (!calls.isEmpty()) account.changed(LuaInstance.this);
                    } catch (RuntimeException failure) {
                        if (previous == null) values.remove(key);
                        else values.put(key, previous);
                        throw failure;
                    }
                    var signal = readers.get(key);
                    return signal == null ? null : signal.advance();
                });
                if (notification != null) notification.run();
                updates.changed();
                return CompletableFuture.completedStage(null);
            } catch (RuntimeException failure) {
                return CompletableFuture.failedStage(failure);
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
                return CompletableFuture.completedStage(null);
            } catch (RuntimeException failure) {
                return CompletableFuture.failedStage(failure);
            }
        }
    }
}
