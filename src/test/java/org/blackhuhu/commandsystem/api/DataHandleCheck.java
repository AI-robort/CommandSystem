package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry.Code;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.backend.command.CommandFrame;
import org.blackhuhu.commandsystem.api.backend.command.CommandSource;
import org.blackhuhu.commandsystem.api.data.ValueContainer;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.database.*;
import org.blackhuhu.commandsystem.api.database.bridge.*;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.identity.DatabaseIdentity;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.backend.ServerBackend;
import org.blackhuhu.commandsystem.database.DirtyListeners;
import org.blackhuhu.commandsystem.database.bridge.BridgeValue;
import org.blackhuhu.commandsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.register_list.BackendMethodRegister;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.DatabaseMethodRegister;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.value.JavaValue;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.blackhuhu.commandsystem.api.backend.command.CommandFrame.Mode.*;
import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromJava;

/** 通过真实的注解扫描、账号视图与命令森林检查签发、监听、嵌套调用及提交。 */
public final class DataHandleCheck {
    private static final DataCodecRegistry CODEC = DataObjectTypeRegister.builtins().create();
    private static final DataObject E = new org.blackhuhu.commandsystem.util.data_object.DataObject();
    private static final UUID PLAYER = UUID.randomUUID(), ACCOUNT = UUID.randomUUID();
    private static Function<CommandFrame, DataObject> operation;
    private static ServerBackend backend;
    private static Store store;
    private static DataHandle first, second;
    private static DataBridge retained;
    private static int constructed;
    private static DatabaseIdentity parentIdentity;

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
                cells.put(id, new BridgeValue(E.with("value", fromJava(CODEC, 0)), next -> {
                    if (failInstall && id.equals("C") && next.get("value").orElseThrow().toJava(Long.class) == 33)
                        throw new IllegalStateException("模拟第二个目标写入失败");
                }, changes::markDirty));
            }
        }

        @RegisterDataHandle(key = "selection")
        private DataHandle select(DatabaseIdentity identity, DataObject request, DataHandle.Builder builder) {
            List<?> ids = request.get("ids").orElseThrow().toJava(List.class);
            var allowed = ids.stream().map(x -> ((ValueContainer) x).toJava(String.class)).distinct().toList();
            var read = allowed.stream().filter(visible::contains).toList();
            var move = allowed.stream().filter(movement::contains).toList();
            check(identity.side() == Side.SERVER && PLAYER.equals(identity.playerId().orElseThrow())
                    && ACCOUNT.equals(identity.accountId().orElseThrow()), "数据库签发身份错误");
            if (!read.isEmpty()) builder.bind("position", E.with("ids", fromJava(CODEC, read)), (data, mark) -> {
                if (mark != null) {
                    held.add(mark);
                    changes.add(mark);
                    if (data.get("signal").isPresent()) mark.markDirty();
                }
                var result = E.with("values", fromJava(CODEC, read.stream().map(k -> cells.get(k).get()).toList()));
                return data.get("local").isPresent() ? result.withLocal("echo", data.get("local").orElseThrow().toJava(Object.class)) : result;
            });
            if (!move.isEmpty()) builder.bind("move", E.with("ids", fromJava(CODEC, move)), data -> {
                calls++;
                int speed = Math.toIntExact(data.get("value").orElseThrow().toJava(Long.class));
                if (speed > 50) throw new IllegalArgumentException("越过本桥的速度限制");
                for (var id : move) cells.get(id).set(data);
                if (data.get("lateFailure").isPresent()) throw new IllegalArgumentException("暂存后拒绝");
                return E.with("accepted", fromJava(CODEC, move));
            });
            return builder.build();
        }
        int value(String id) { return Math.toIntExact(cells.get(id).committed().get("value").orElseThrow().toJava(Long.class)); }
    }

    @BackendMethod(key = "units", side = Side.SERVER) @Version("1")
    private static final class Commands extends Base {
        @Command(template = "run", side = Side.SERVER)
        DataObject run(CommandFrame frame, DataObject args) { return operation.apply(frame); }

        @Command(template = "move <id> <speed:long>", side = Side.SERVER)
        DataObject move(CommandFrame frame, DataObject args) {
            check(frame.parentId().isPresent() && frame.depth() == 1 && !frame.id().equals(frame.rootId()), "子帧身份");
            check(frame.source().accountId().orElseThrow().equals(ACCOUNT), "原账号丢失");
            if (parentIdentity != null) check(frame.identity() == parentIdentity, "子调用更换了原身份证");
            return move(frame.database(), frame.identity(), args);
        }

        // 内部业务函数只拿数据库入口和身份证，不能访问指令栈。
        private DataObject move(DataHandle.Access database, DatabaseIdentity identity, DataObject args) {
            try (var handle = database.open(identity, "units:selection", E.with("ids", fromJava(CODEC, List.of(args.get("id").orElseThrow().toJava(String.class)))))) {
                return handle.call("move", E.with("value", args.get("speed").orElseThrow().current()));
            }
        }

        @Command(template = "cycle", side = Side.SERVER)
        DataObject cycle(CommandFrame frame, DataObject args) { return frame.call("cycle"); }

        @Command(template = "later", side = Side.SERVER)
        CompletionStage<DataObject> later(CommandFrame frame, DataObject args) {
            try (var handle = select(frame, "A")) { handle.call("move", E.with("value", fromJava(CODEC, 17))); }
            return frame.afterCommit(() -> CompletableFuture.completedFuture(E.with("committed", fromJava(CODEC, store.value("A")))));
        }

        @Command(template = "origin", side = Side.SERVER)
        DataObject origin(CommandFrame frame, DataObject args) { return E.with("kind", fromJava(CODEC, frame.source().kind().name())); }
    }

    @RegisterDatabase(key = "bad", side = Side.SERVER) @Version("1")
    private static final class Invalid extends Base {
        @RegisterDataHandle(key = "static")
        static DataHandle bad(DatabaseIdentity identity, DataObject args, DataHandle.Builder builder) { throw new AssertionError(); }
    }

    private static DataHandle select(CommandFrame frame, String... keys) {
        return frame.database().open(frame.identity(), "units:selection", E.with("ids", fromJava(CODEC, List.of(keys))));
    }

    public static void main(String[] args) throws Exception {
        var stores = new DatabaseMethodRegister();
        var methods = new BackendMethodRegister();
        var rules = AutoRegistry.rules(() -> {
            AutoRegistry.registerVersionedHandler(RegisterDatabase.class, stores, Map.of(
                    DataGetter.class, stores::scanGetters, RegisterDataHandle.class, stores::scanHandles,
                    Bake.class, stores::scanBakeMethods));
            AutoRegistry.registerVersionedHandler(BackendMethod.class, methods, Map.of(Command.class, methods::scanCommands));
        });
        AutoRegistry.scan(VersionRegistrationCheck.read(Store.class, Commands.class), Dist.DEDICATED_SERVER, "example", rules);
        AutoRegistry.registerMembers(rules, Dist.DEDICATED_SERVER);
        var invalid = new DatabaseMethodRegister();
        AutoRegistry.scan(VersionRegistrationCheck.read(Invalid.class), Dist.DEDICATED_SERVER, "example",
                Map.of(RegisterDatabase.class.getName(), invalid));
        try (var master = new ServerDatabaseRegistryImpl()) {
            expect(IllegalArgumentException.class, () -> invalid.scanHandles(RegisterDataHandle.class, Dist.DEDICATED_SERVER));
            expect(IllegalStateException.class, () -> invalid.install(Side.SERVER, master));
            stores.install(Side.SERVER, master);
            master.registerDataHandle("units:manual", Store::select);
            master.registerDataHandle("units:invalid_scope", (storage, identity, request, builder) ->
                    builder.bind("test", E.with("list", fromJava(CODEC, List.of(E.withLocal("ref", storage)))), data -> data).build());
            expect(IllegalArgumentException.class, () -> master.registerDataHandle("units:manual", Store::select));
            expect(IllegalArgumentException.class, () -> master.registerDataHandle("other:manual", Store::select));
            master.putAccount(ACCOUNT, E.with("playerId", fromJava(CODEC, PLAYER)).with("accountId", fromJava(CODEC, ACCOUNT)));
            var account = master.forPlayer(PLAYER);
            backend = new ServerBackend(CODEC, () -> Side.SERVER, () -> account);
            methods.install(Side.SERVER, backend);
            backend.init(E);
            check(constructed == 0, "登记提前创建存储");
            var original = account.identity();
            checkIdentities(master, account, original);
            expect(IllegalArgumentException.class, () -> account.open(original, "units:invalid_scope", E));
            run(f -> {
                check(f.source().kind() == CommandSource.Kind.PLAYER && PLAYER.equals(f.source().id()), "调用来源");
                var req = E.with("ids", fromJava(CODEC, List.of("A", "B", "C", "hidden")));
                first = f.database().open(f.identity(), "units:manual", req);
                second = select(f, "A", "C");
                check(first != second && first.bridges().size() == 2 && constructed == 1, "句柄与存储隔离");
                check(first.scope("position").get("ids").orElseThrow().toJava(List.class).size() == 3, "可见范围");
                check(first.scope("move").get("ids").orElseThrow().toJava(List.class).size() == 2, "可控范围");
                expect(UnsupportedOperationException.class, () -> first.bridges().clear());
                Object ref = new Object();
                check(first.call("position", E.withLocal("local", ref)).get("echo").orElseThrow().toJava(Object.class) == ref,
                        "同端桥调用丢失原始引用");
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
            run(f -> first.call("move", E.with("value", fromJava(CODEC, 100))), Code.EXECUTION_FAILED);
            run(f -> {
                try { first.call("move", E.with("value", fromJava(CODEC, 42)).with("lateFailure", fromJava(CODEC, true))); }
                catch (IllegalArgumentException ignored) {}
                return E;
            }, Code.EXECUTION_FAILED);
            check(store.value("A") == 0 && store.value("C") == 0, "越界输入或捕获异常改变状态");
            listeners();
            publishedFields(master, account);
            independentRead(master, account);
            nested();
            run(f -> {
                first = select(f, "A");
                return E;
            }, Code.SUCCESS);
            queue();
            UUID next = UUID.randomUUID();
            master.putAccount(next, E.with("playerId", fromJava(CODEC, PLAYER)).with("accountId", fromJava(CODEC, next)));
            master.bindAccount(PLAYER, next);
            master.bindAccount(PLAYER, ACCOUNT);
            check(first.isClosed(), "切回同一账号复活旧句柄");
            var restored = master.forPlayer(PLAYER);
            expect(SecurityException.class, () -> restored.open(original, "units:manual", E));
            backend.saveOnRelease();
        }
        System.out.println("DataHandleCheck OK");
    }

    private static void checkIdentities(ServerDatabaseRegistryImpl master, ServerDatabaseRegistry account,
                                        DatabaseIdentity original) {
        record Copy(Side side, Optional<UUID> playerId, Optional<UUID> accountId) implements DatabaseIdentity {}
        var fake = new Copy(original.side(), original.playerId(), original.accountId());
        expect(SecurityException.class, master::identity);
        expect(SecurityException.class, () -> master.open(original, "units:manual", E));
        expect(SecurityException.class, () -> master.storageByAccount(ACCOUNT).orElseThrow().identity());
        expect(SecurityException.class, () -> account.open(fake, "units:manual", E));
        UUID stranger = UUID.randomUUID(), other = UUID.randomUUID();
        var unbound = master.forPlayer(stranger);
        check(unbound.identity().accountId().isEmpty(), "未绑定玩家获得了账号");
        expect(SecurityException.class, () -> unbound.open(unbound.identity(), "units:manual", E));
        master.putAccount(other, E.with("playerId", fromJava(CODEC, stranger)).with("accountId", fromJava(CODEC, other)));
        var foreign = master.forPlayer(stranger);
        var foreignId = foreign.identity();
        var request = E.with("playerId", fromJava(CODEC, PLAYER)).with("accountId", fromJava(CODEC, ACCOUNT)).with("ids", fromJava(CODEC, List.of("A")));
        expect(SecurityException.class, () -> account.open(foreignId, "units:selection", request));
        expect(SecurityException.class, () -> foreign.open(original, "units:selection", request));
        run(f -> {
            check(f.identity() == f.identity() && account.identity() == f.identity(), "当前帧未固定身份证");
            expect(SecurityException.class, () -> f.database().open(fake, "units:manual", request));
            expect(SecurityException.class, () -> f.database().open(foreignId, "units:manual", request));
            expect(SecurityException.class, () -> foreign.open(foreignId, "units:manual", request));
            return E;
        }, Code.SUCCESS);
        try (var otherServer = new ServerDatabaseRegistryImpl()) {
            otherServer.putAccount(ACCOUNT, E.with("playerId", fromJava(CODEC, PLAYER)).with("accountId", fromJava(CODEC, ACCOUNT)));
            var otherId = otherServer.forPlayer(PLAYER).identity();
            expect(SecurityException.class, () -> account.open(otherId, "units:manual", request));
        }
        check(constructed == 0, "身份检查失败前已创建了存储");
    }

    private static void publishedFields(ServerDatabaseRegistryImpl master, ServerDatabaseRegistry account) {
        var published = E.with("value", fromJava(CODEC, 3));
        var changes = new DirtyListeners();
        var reads = new AtomicInteger();
        master.<Store>registerDataHandle("units:published", (storage, identity, request, builder) ->
                builder.bind("read", E, (data, mark) -> {
                    changes.add(mark);
                    reads.incrementAndGet();
                    return published;
                }).build());

        var notices = new AtomicInteger();
        var dirty = new DirtyMarkTransfer(notices::incrementAndGet);
        try (var handle = account.open(account.identity(), "units:published", E)) {
            var result = handle.call("read", E, dirty);
            var held = result.get("value").orElseThrow();
            published.put("value", fromJava(CODEC, 5));
            check(result == published && held.toJava(Long.class) == 3
                    && result.get("value").orElseThrow().toJava(Long.class) == 5 && !dirty.isDirty(),
                    "同类型更新应替换字段，旧链不能被改写，容器不能主动置脏");
            published.put("value", new JavaValue<>(7));
            check(!dirty.isDirty() && held.toJava(Long.class) == 3, "切换类别改动旧引用或自动通知");
            changes.markDirty();
            changes.markDirty();
            check(notices.get() == 1 && dirty.markClean(), "桥的数据源应合并同一轮脏通知");
            var refreshed = handle.call("read", E, dirty);
            check(refreshed.get("value").orElseThrow().toJava(Integer.class) == 7 && refreshed.get("value").orElseThrow() != held
                    && reads.get() == 2, "收到通知后应通过原桥重新取得字段");
        }
        changes.markDirty();
        check(!dirty.isDirty(), "关闭后不再通知");
    }

    private static void independentRead(ServerDatabaseRegistryImpl master, ServerDatabaseRegistry account) {
        var request = E.with("ids", fromJava(CODEC, List.of("A")));
        var signing = new AtomicBoolean(true);
        var expiring = master.forConnection(PLAYER, signing::get);
        var issued = new DataHandle[1];
        master.<Store>registerDataHandle("units:expire", (storage, identity, data, builder) -> {
            issued[0] = storage.select(identity, data, builder);
            signing.set(false);
            return issued[0];
        });
        expect(SecurityException.class, () -> expiring.open(expiring.identity(), "units:expire", request));
        check(issued[0].isClosed(), "签发期间断开连接后仍返回了有效句柄");

        var connected = new AtomicBoolean(true);
        var connection = master.forConnection(PLAYER, connected::get);
        var card = connection.identity();
        var mark = new DirtyMarkTransfer();
        try (var handle = connection.open(card, "units:selection", request)) {
            var data = handle.call("position", E.with("signal", fromJava(CODEC, true)), mark);
            check(data.get("values").orElseThrow().toJava(List.class).size() == 1 && mark.markClean(), "独立读取未返回数据或激活监听");
            int before = store.value("A");
            expect(IllegalStateException.class, () -> handle.call("move", E.with("value", fromJava(CODEC, 3))));
            check(store.value("A") == before, "独立读取错误发布了修改");
            run(f -> {
                expect(SecurityException.class, () -> handle.scope("position"));
                return E;
            }, Code.SUCCESS);
            connected.set(false);
            check(handle.isClosed(), "原连接断开后句柄仍可用");
            expect(SecurityException.class, () -> account.open(card, "units:manual", request));
            store.changes.markDirty();
            check(!mark.isDirty(), "已断开连接的监听仍在交付");
        }

        try (var handle = account.open(account.identity(), "units:selection", request)) {
            var dirty = new DirtyMarkTransfer();
            var before = handle.call("position", E, dirty);
            int old = position(before);
            var scope = handle.scope("position");
            scope.put("ids", fromJava(CODEC, List.of("hidden")));
            request.put("ids", fromJava(CODEC, List.of("hidden")));
            check(handle.scope("position").get("ids").equals(E.with("ids", fromJava(CODEC, List.of("A"))).get("ids")),
                    "修改申请数据或已交付范围不应影响授权依据");
            var resultRow = (ValueContainer) before.get("values").orElseThrow().toJava(List.class).getFirst();
            var localRow = resultRow.toJava(DataObject.class);
            localRow.put("value", fromJava(CODEC, 80));
            check(position(before) == 80 && store.value("A") == old && !dirty.isDirty(),
                    "修改已交付数据不能绕过写桥或置脏");
            localRow.put("value", fromJava(CODEC, old));
            var draft = before.with("values", fromJava(CODEC, List.of(E.with("value", fromJava(CODEC, 99)))));
            check(position(draft) == 99 && position(before) == old && store.value("A") == old && !dirty.isDirty(),
                    "派生快照不应写回或置脏");
            run(f -> {
                try (var writer = select(f, "A")) {
                    writer.call("move", E.with("value", fromJava(CODEC, 10)).with("lateFailure", fromJava(CODEC, true)));
                }
                return E;
            }, Code.EXECUTION_FAILED);
            check(!dirty.isDirty() && position(handle.call("position", E)) == old, "失败的桥调用写回或置脏");
            run(f -> {
                parentIdentity = f.identity();
                try {
                    var reply = f.call("move A 12");
                    check("SUCCESS".equals(reply.get("code").orElseThrow().toJava(String.class)), "内部函数未取得可写句柄");
                    check(store.value("A") == old && !dirty.isDirty(), "子调用提前发布或置脏");
                } finally {
                    parentIdentity = null;
                }
                return E;
            }, Code.SUCCESS);
            check(store.value("A") == 12 && dirty.markClean(), "可写句柄没有提交或置脏");
            var after = handle.call("position", E, dirty);
            check(position(before) == old && position(after) == 12 && !dirty.isDirty(),
                    "重新读取应取得新快照，旧快照保持原值");
        }
    }

    private static int position(DataObject response) {
        ValueContainer row = (ValueContainer) response.get("values").orElseThrow().toJava(List.class).getFirst();
        return Math.toIntExact(row.toJava(DataObject.class).get("value").orElseThrow().toJava(Long.class));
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
            handle.call("position", E.with("signal", fromJava(CODEC, true)), mark);
            handle.close();
            return E;
        }, Code.SUCCESS);
        check(!mark.isDirty(), "关闭后激活了待登记监听");
        run(f -> {
            var h = select(f, "A");
            h.call("position", E.with("signal", fromJava(CODEC, true)), mark);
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
        run(f -> retained.call(E.with("value", fromJava(CODEC, 7))), Code.SUCCESS);
        store.movement.add("C");
        run(f -> retained.call(E.with("value", fromJava(CODEC, 8))), Code.SUCCESS);
        check(store.value("A") == 8 && store.value("C") == 0, "原桥权限重新扩大");
        first.close();
        run(f -> {
            try (var h = select(f, "A")) { h.call("move", E.with("value", fromJava(CODEC, 10))); }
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
                var originalCode = reply.get("code").orElseThrow().toJava(String.class);
                var edited = reply.with("code", fromJava(CODEC, "edited"));
                check(edited.get("code").orElseThrow().toJava(String.class).equals("edited") && reply.get("code").orElseThrow().toJava(String.class).equals(originalCode),
                        "派生快照改变了已交付的子指令回执");
                expect(UnsupportedOperationException.class, () -> reply.values().clear());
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
            var response = select(f, "A").call("position", E);
            check(position(response) == 8, "父帧未看到暂存数据");
            return E;
        }, Code.SUCCESS);
        var batch = List.of("move A 9", "move B 11", "move C 13");
        run(f -> { f.callAll(batch, SERIAL); return E; }, Code.FORBIDDEN);
        check(store.value("A") == 8 && store.value("C") == 0, "串行未丢弃");
        run(f -> {
            var replies = f.callAll(batch, PARALLEL);
            check(replies.size() == 3 && replies.get(1).get("code").orElseThrow().toJava(String.class).equals("FORBIDDEN"), "分支回执");
            check(store.value("A") == 8, "子帧提前发布");
            return E;
        }, Code.SUCCESS);
        check(store.value("A") == 9 && store.value("C") == 13, "并行跳过失败");
        run(f -> { f.callAll(List.of("move A 11", "move A 12"), PARALLEL); return E; }, Code.EXECUTION_FAILED);
        check(store.value("A") == 9, "并行冲突覆盖");
        run(f -> { f.call("move B 1"); return E; }, Code.SUCCESS);
        run(f -> {
            var reply = f.call("move B 1");
            reply.put("code", fromJava(CODEC, "SUCCESS"));
            f.propagate(reply);
            return E;
        }, Code.FORBIDDEN);
        run(f -> { f.propagate(f.call("move B 1")); return E; }, Code.FORBIDDEN);
        run(f -> { f.call("move A 5"); try { f.reject("取消"); } catch (RuntimeException ignored) {} return E; },
                Code.EXECUTION_FAILED);
        check(store.value("A") == 9, "捕获异常后错误提交");
        check(reply("later", Code.SUCCESS).get("data").orElseThrow().toJava(DataObject.class).get("committed").orElseThrow().toJava(Long.class) == 17, "提交后动作顺序");
        reply("cycle", Code.EXECUTION_FAILED);
    }

    private static void queue() {
        var issued = backend.system();
        var result = backend.dispatcher().execute(issued, "origin", null).toCompletableFuture();
        check(!result.isDone(), "未入队");
        backend.tick();
        check(result.join().get("data").orElseThrow().toJava(DataObject.class).get("kind").orElseThrow().toJava(String.class).equals("SYSTEM"), "系统来源错误");
        var expired = backend.virtualPlayer(UUID.randomUUID(), () -> false);
        var denied = backend.execute(expired, "origin", null).toCompletableFuture();
        backend.tick();
        check(denied.join().get("code").orElseThrow().toJava(String.class).equals("FORBIDDEN"), "失效虚拟主体通过");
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
        check(r.get("code").orElseThrow().toJava(String.class).equals(code.name()), input + ": expected " + code + ", got " + r.get("code").orElseThrow().toJava(String.class));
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
