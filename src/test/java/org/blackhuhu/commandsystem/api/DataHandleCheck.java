package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry.Code;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.backend.command.CommandFrame;
import org.blackhuhu.commandsystem.api.backend.command.CommandSource;
import org.blackhuhu.commandsystem.api.database.*;
import org.blackhuhu.commandsystem.api.database.bridge.*;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.register_list.BackendMethodRegister;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.DatabaseMethodRegister;
import org.blackhuhu.commandsystem.subsystem.backend.command.ServerBackend;
import org.blackhuhu.commandsystem.subsystem.database.DirtyListeners;
import org.blackhuhu.commandsystem.subsystem.database.bridge.BridgeValue;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.blackhuhu.commandsystem.api.backend.command.CommandFrame.Mode.*;

/** 通过真实的注解扫描、账号视图与命令森林检查签发、监听、嵌套调用及提交。 */
public final class DataHandleCheck {
    private static final DataObject E = DataObjectTypeRegister.builtins().create().builder().build();
    private static final UUID PLAYER = UUID.randomUUID(), ACCOUNT = UUID.randomUUID();
    private static Function<CommandFrame, DataObject> operation;
    private static ServerBackend backend;
    private static Store store;
    private static DataHandle first, second;
    private static DataBridge retained;
    private static int constructed;

    private abstract static class Base implements Module {
        @Override public void init(DataObject data) {}
        @Override public boolean has(String key, Class<?> type, Class<?>... other) { return false; }
        @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... other) { return Optional.empty(); }
        @Override public void saveOnRelease() {}
        @Override public boolean release(String key) { return false; }
    }

    @RegisterDatabase(key = "units", side = Side.SERVER) @Version("1")
    private static final class Store extends Base {
        final Set<String> movement = new HashSet<>(List.of("A", "C"));
        final Set<String> visible = new HashSet<>(List.of("A", "B", "C"));
        final DirtyListeners changes = new DirtyListeners();
        final Set<DirtyMarkTransfer> held = new HashSet<>();
        final Map<String, BridgeValue> cells = new HashMap<>();
        boolean failInstall;
        int calls;
        Store() {
            constructed++;
            for (String id : visible) {
                cells.put(id, new BridgeValue(E.with("value", 0), next -> {
                    if (failInstall && id.equals("C") && next.getInt("value") == 33)
                        throw new IllegalStateException("模拟第二个目标写入失败");
                }, changes::markDirty));
            }
        }

        @RegisterDataHandle(key = "selection")
        private DataHandle select(CommandFrame frame, DataObject request) {
            var allowed = request.getList("ids").stream().map(x ->
                    E.toBuilder().put("id", x).build().getString("id")).distinct().toList();
            var read = allowed.stream().filter(visible::contains).toList();
            var move = allowed.stream().filter(movement::contains).toList();
            var builder = frame.database().handle();
            if (!read.isEmpty()) builder.bind("position", E.with("ids", read), (data, mark) -> {
                if (mark != null) {
                    held.add(mark);
                    changes.add(mark);
                    if (data.get("signal").isPresent()) mark.markDirty();
                }
                return E.with("values", read.stream().map(k -> cells.get(k).get()).toList());
            });
            if (!move.isEmpty()) builder.bind("move", E.with("ids", move), data -> {
                calls++;
                int speed = data.getInt("value");
                if (speed > 50) throw new IllegalArgumentException("越过本桥的速度限制");
                for (var id : move) cells.get(id).set(data);
                if (data.get("lateFailure").isPresent()) throw new IllegalArgumentException("暂存后拒绝");
                return E.with("accepted", move);
            });
            return builder.build();
        }
        int value(String id) { return cells.get(id).committed().getInt("value"); }
    }

    @BackendMethod(key = "units", side = Side.SERVER) @Version("1")
    private static final class Commands extends Base {
        @Command(template = "run", side = Side.SERVER)
        DataObject run(CommandFrame frame, DataObject args) { return operation.apply(frame); }

        @Command(template = "move <id> <speed:long>", side = Side.SERVER)
        DataObject move(CommandFrame frame, DataObject args) {
            check(frame.parentId().isPresent() && frame.depth() == 1 && !frame.id().equals(frame.rootId()), "子帧身份");
            check(frame.source().accountId().orElseThrow().equals(ACCOUNT), "原账号丢失");
            try (var handle = select(frame, args.getString("id"))) {
                return handle.call("move", E.with("value", args.getInt("speed")));
            }
        }

        @Command(template = "cycle", side = Side.SERVER)
        DataObject cycle(CommandFrame frame, DataObject args) { return frame.call("cycle"); }

        @Command(template = "later", side = Side.SERVER)
        CompletionStage<DataObject> later(CommandFrame frame, DataObject args) {
            try (var handle = select(frame, "A")) { handle.call("move", E.with("value", 17)); }
            return frame.afterCommit(() -> CompletableFuture.completedFuture(E.with("committed", store.value("A"))));
        }

        @Command(template = "origin", side = Side.SERVER)
        DataObject origin(CommandFrame frame, DataObject args) { return E.with("kind", frame.source().kind().name()); }
    }

    @RegisterDatabase(key = "bad", side = Side.SERVER) @Version("1")
    private static final class Invalid extends Base {
        @RegisterDataHandle(key = "static")
        static DataHandle bad(CommandFrame frame, DataObject args) { throw new AssertionError(); }
    }

    private static DataHandle select(CommandFrame frame, String... keys) {
        return frame.database().open("units:selection", E.with("ids", List.of(keys)));
    }

    public static void main(String[] args) throws Exception {
        var stores = new DatabaseMethodRegister();
        var methods = new BackendMethodRegister();
        AutoRegistry.scan(VersionRegistrationCheck.read(Store.class, Commands.class), Dist.DEDICATED_SERVER, "example",
                Map.of(RegisterDatabase.class.getName(), stores, BackendMethod.class.getName(), methods));
        var invalid = new DatabaseMethodRegister();
        AutoRegistry.scan(VersionRegistrationCheck.read(Invalid.class), Dist.DEDICATED_SERVER, "example",
                Map.of(RegisterDatabase.class.getName(), invalid));
        try (var master = new ServerDatabaseRegistryImpl()) {
            expect(IllegalArgumentException.class, () -> invalid.install(Side.SERVER, master));
            stores.install(Side.SERVER, master);
            master.registerDataHandle("units:manual", Store::select);
            expect(IllegalArgumentException.class, () -> master.registerDataHandle("units:manual", Store::select));
            expect(IllegalArgumentException.class, () -> master.registerDataHandle("other:manual", Store::select));
            master.putAccount(ACCOUNT, E.with("playerId", PLAYER).with("accountId", ACCOUNT));
            var account = master.forPlayer(PLAYER);
            backend = (ServerBackend) methods.create(Side.SERVER, DataObjectTypeRegister.builtins().create(),
                    () -> Side.SERVER, () -> account);
            backend.init(E);
            check(constructed == 0, "登记提前创建存储");
            expect(IllegalStateException.class, () -> master.open("units:manual", E));
            run(f -> {
                check(f.source().kind() == CommandSource.Kind.PLAYER && PLAYER.equals(f.source().id()), "调用来源");
                var req = E.with("ids", List.of("A", "B", "C", "hidden"));
                first = f.database().open("units:manual", req);
                second = select(f, "A", "C");
                check(first != second && first.bridges().size() == 2 && constructed == 1, "句柄与存储隔离");
                check(first.scope("position").getList("ids").size() == 3, "可见范围");
                check(first.scope("move").getList("ids").size() == 2, "可控范围");
                expect(UnsupportedOperationException.class, () -> first.bridges().clear());
                retained = first.bridges().get("move");
                return E;
            }, Code.SUCCESS);
            store = (Store) account.get("units", Module.class).orElseThrow();
            run(f -> {
                expect(UnsupportedOperationException.class, () -> first.call("move", E, new DirtyMarkTransfer()));
                check(store.calls == 0, "不支持监听的桥被执行");
                return E;
            }, Code.SUCCESS);
            run(f -> select(f, "hidden").call("move", E), Code.FORBIDDEN);
            run(f -> first.call("move", E.with("value", 100)), Code.EXECUTION_FAILED);
            run(f -> {
                try { first.call("move", E.with("value", 42).with("lateFailure", true)); }
                catch (IllegalArgumentException ignored) {}
                return E;
            }, Code.EXECUTION_FAILED);
            check(store.value("A") == 0 && store.value("C") == 0, "越界输入或捕获异常改变状态");
            listeners();
            nested();
            run(f -> {
                first = select(f, "A");
                return E;
            }, Code.SUCCESS);
            queue();
            UUID next = UUID.randomUUID();
            master.putAccount(next, E.with("playerId", PLAYER).with("accountId", next));
            master.bindAccount(PLAYER, next);
            master.bindAccount(PLAYER, ACCOUNT);
            check(first.isClosed(), "切回同一账号复活旧句柄");
            backend.saveOnRelease();
        }
        System.out.println("DataHandleCheck OK");
    }

    private static void listeners() {
        var count = new AtomicInteger();
        var mark = new DirtyMarkTransfer(count::incrementAndGet);
        run(f -> {
            first.call("position", E, mark);
            first.call("position", E, mark);
            first.call("position", E, null);
            second.call("position", E, mark);
            check(store.held.size() == 2, "相同句柄重复监听或跨句柄串用");
            return E;
        }, Code.SUCCESS);
        first.close();
        first.close();
        store.changes.markDirty();
        store.changes.markDirty();
        check(mark.markClean() && count.get() == 1, "关闭一个句柄影响另一句柄或重复回调");
        second.close();
        store.changes.markDirty();
        check(!mark.isDirty(), "关闭后迟到通知");
        expect(IllegalStateException.class, () -> retained.call(E));
        run(f -> {
            var handle = select(f, "A");
            handle.call("position", E.with("signal", true), mark);
            handle.close();
            return E;
        }, Code.SUCCESS);
        check(!mark.isDirty(), "关闭后激活了待登记监听");
        run(f -> {
            var h = select(f, "A");
            h.call("position", E.with("signal", true), mark);
            check(!mark.isDirty(), "根提交前发出通知");
            first = h;
            return E;
        }, Code.SUCCESS);
        check(mark.markClean(), "首次读取期间变化丢失");
        first.close();
        run(f -> {
            first = select(f, "A", "C");
            retained = first.bridges().get("move");
            return E;
        }, Code.SUCCESS);
        store.movement.remove("C");
        run(f -> retained.call(E.with("value", 7)), Code.SUCCESS);
        store.movement.add("C");
        run(f -> retained.call(E.with("value", 8)), Code.SUCCESS);
        check(store.value("A") == 8 && store.value("C") == 0, "原桥权限重新扩大");
        first.close();
        run(f -> {
            try (var h = select(f, "A")) { h.call("move", E.with("value", 10)); }
            store.movement.remove("A");
            return E;
        }, Code.FORBIDDEN);
        store.movement.add("A");
        check(store.value("A") == 8, "提交时没有复核归属");
    }

    private static void nested() {
        run(f -> {
            for (var input : List.of("unknown", "move B 1", "move A 2")) {
                var reply = f.call(input);
                expect(UnsupportedOperationException.class, () -> reply.markChanged("code"));
            }
            return E;
        }, Code.SUCCESS);
        run(f -> {
            try (var h = select(f, "A", "C")) {
                var allowed = h.scope("move");
                store.movement.remove("C");
                return allowed;
            }
        }, Code.FORBIDDEN);
        store.movement.add("C");
        run(f -> {
            f.callAll(List.of("move A 6", "move A 8"), SERIAL);
            var position = select(f, "A").call("position", E).getList("values").getFirst();
            check(E.toBuilder().put("row", position).build().getInt("row.value") == 8, "父帧未看到暂存数据");
            return E;
        }, Code.SUCCESS);
        var batch = List.of("move A 9", "move B 11", "move C 13");
        run(f -> { f.callAll(batch, SERIAL); return E; }, Code.FORBIDDEN);
        check(store.value("A") == 8 && store.value("C") == 0, "串行未丢弃");
        run(f -> {
            var replies = f.callAll(batch, PARALLEL);
            check(replies.size() == 3 && replies.get(1).getString("code").equals("FORBIDDEN"), "分支回执");
            check(store.value("A") == 8, "子帧提前发布");
            return E;
        }, Code.SUCCESS);
        check(store.value("A") == 9 && store.value("C") == 13, "并行跳过失败");
        run(f -> { f.callAll(List.of("move A 11", "move A 12"), PARALLEL); return E; }, Code.EXECUTION_FAILED);
        check(store.value("A") == 9, "并行冲突覆盖");
        run(f -> { f.call("move B 1"); return E; }, Code.SUCCESS);
        run(f -> { f.propagate(f.call("move B 1")); return E; }, Code.FORBIDDEN);
        run(f -> { f.call("move A 5"); try { f.reject("取消"); } catch (RuntimeException ignored) {} return E; },
                Code.EXECUTION_FAILED);
        check(store.value("A") == 9, "捕获异常后错误提交");
        check(reply("later", Code.SUCCESS).getInt("data.committed") == 17, "提交后动作顺序");
        reply("cycle", Code.EXECUTION_FAILED);
    }

    private static void queue() {
        var issued = backend.system();
        var result = backend.dispatcher().execute(issued, "origin", null).toCompletableFuture();
        check(!result.isDone(), "未入队");
        backend.tick();
        check(result.join().getString("data.kind").equals("SYSTEM"), "系统来源错误");
        var expired = backend.virtualPlayer(UUID.randomUUID(), () -> false);
        var denied = backend.execute(expired, "origin", null).toCompletableFuture();
        backend.tick();
        check(denied.join().getString("code").equals("FORBIDDEN"), "失效虚拟主体通过");
        store.failInstall = true;
        run(f -> { f.callAll(List.of("move A 32", "move C 33"), SERIAL); return E; }, Code.INTERNAL);
        check(store.value("A") == 17 && store.value("C") == 13, "回写失败未恢复");
        check(backend.state() == org.blackhuhu.commandsystem.api.backend.command.CommandDispatcher.State.FAILED, "故障未隔离");
    }

    private static void run(Function<CommandFrame, DataObject> action, Code code) {
        operation = action;
        reply("run", code);
        operation = null;
    }

    private static DataObject reply(String input, Code code) {
        var r = backend.execute(input).toCompletableFuture().join();
        check(r.getString("code").equals(code.name()), input + ": expected " + code + ", got " + r.getString("code"));
        return r;
    }

    private static void expect(Class<? extends Throwable> type, Runnable run) {
        try { run.run(); }
        catch (Throwable failure) {
            if (type.isInstance(failure)) return;
            throw new AssertionError("unexpected exception", failure);
        }
        throw new AssertionError("missing " + type.getName());
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }
}
