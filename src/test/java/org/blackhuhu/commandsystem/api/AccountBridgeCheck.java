package org.blackhuhu.commandsystem.api;

import net.minecraft.nbt.CompoundTag;
import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataBridge;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.subsystem.file_save.RegisterFileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.PlayerIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.server.WorldAccounts;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class AccountBridgeCheck {
    static final UUID A = UUID.randomUUID(), B = UUID.randomUUID();
    static final PlayerIdentity alice = () -> A, bob = () -> B;
    static final CallIdentity.SystemIdentity system = new CallIdentity.SystemIdentity() {};
    static final AtomicInteger created = new AtomicInteger(), loaded = new AtomicInteger(), reads = new AtomicInteger();
    static boolean allow = true;
    static DirtyMarkTransfer signal;
    static CompletableFuture<Void> resume, entered;

    @RegisterDatabase("profile") @Version("1")
    public static class Profile implements DataStorage {
        Profile() { created.incrementAndGet(); }
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public void load(DataNode node, DataObject initial) {
            loaded.incrementAndGet();
            node.putLocal("runtime", new Object());
            if (initial != null) update(node, initial);
        }
        @Override public void update(DataNode node, DataObject input) {
            node.put(input);
            if (number(input) < 0) throw new IllegalArgumentException("expected rollback");
        }
        @RegisterDataBridge("value") private CompletionStage<DataObject> read(DataTable table, DataObject data,
                                                                             DirtyMarkTransfer mark) {
            signal = mark;
            reads.incrementAndGet();
            return table.getDataNode("profile").thenApply(n -> n.get().orElseGet(() -> number(0)));
        }
        @RegisterDataBridge CompletionStage<DataObject> write(DataTable table, DataObject data) {
            return table.getDataNode("profile").thenApply(n -> { n.put(data); return data; });
        }
        @RegisterDataBridge CompletionStage<DataObject> invalid(DataTable table, DataObject data) {
            return table.getDataNode("profile").thenApply(n -> {
                n.put(number(123));
                return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("node", n, "table", table));
            });
        }
        CompletionStage<DataObject> pending(DataTable table, DataObject data) {
            return table.getDataNode("profile").thenCompose(node -> {
                node.put(number(99));
                entered.complete(null);
                return resume.thenApply(nothing -> { node.put(data); return data; });
            });
        }
    }

    @RegisterFileModule("extra") @Version("1")
    public static class Extra implements FileModule {
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public Optional<File> resolve(String request) { return Optional.empty(); }
        @RegisterDataBridge private CompletionStage<DataObject> touch(DataTable table, DataObject input) {
            return table.getDataNode("extra").thenApply(n -> { n.put(input); return n.get().orElseThrow(); });
        }
    }

    @RegisterDataHandle("test") @Version("1")
    public static class Handle {
        static DataHandle getHandle(DataTable table, String key, DataObject data) {
            var storage = table.bridges("profile", Profile.class);
            return table.handle(Map.of(
                    "read", storage.wrap("value", () -> true),
                    "write", storage.wrap(Profile::write, () -> allow, input -> input != null && number(input) >= 0),
                    "delay", storage.wrap(Profile::pending, () -> allow),
                    "denied", storage.wrap(Profile::write, () -> false),
                    "child", table.bridges("root_file", DataStorage.class).child("extra", Extra.class)
                            .wrap("touch", () -> true)));
        }
    }

    public static void main(String[] args) throws Exception {
        var rules = RegistryScan.rules();
        RegistryScan.scan(VersionRegistrationCheck.read(Profile.class, Handle.class, Extra.class), Dist.CLIENT, "accounts", rules);
        RegistryScan.registerMembers(rules, Dist.CLIENT);
        var world = new WorldAccounts();
        ClientManager.Lifecycle.start();
        ServerAccountManager.Lifecycle.start(null, world, ignored -> {});
        try {
            var client = ClientManager.getInstance();
            var server = ServerAccountManager.getInstance();
            var sys = server.getSystemAccount().getAccount();
            check(client.getPlayerAccount() != client.getSystemAccount() && client.getPlayerAccount().getAccount() == null,
                    "客户端持有服务端账号或共用表");
            var guest = server.call(alice, "test", null);
            check(await(guest.get("child", number(123))).values().isEmpty()
                    && !guest.getBridges().get("child").getDirtyMark().getAsBoolean(), "未绑定时访问了账号节点");
            check(server.createAccount(alice) && server.createAccount(bob) && !server.createAccount(alice), "重复创建账号");
            check(guest.getBridges().get("child").getDirtyMark().getAsBoolean()
                    && code(await(guest.get("child", number(321)))).equals("REAPPLY"), "建号后旧权限仍有效");
            UUID a = server.getAccountUuid(alice), b = server.getAccountUuid(bob);
            check(!a.equals(b) && !sys.equals(a) && !server.setAccount(alice, sys), "玩家账号与系统账号混淆");
            DataTable table = server.getDataTable(a);
            DataHandle handle = server.call(alice, "test", null);
            check(handle.key().orElseThrow().equals("200") && handle.getBridges().size() == 4 &&
                    !handle.getBridges().containsKey("denied") && created.get() == 0, "签发提前加载或越权");
            PermissionBridge read = handle.getBridges().get("read");
            var other = server.call(alice, "test", null).getBridges().get("read");
            var tasks = new java.util.ArrayList<CompletableFuture<Void>>();
            for (int i = 0; i < 24; i++) tasks.add(read.prepare().toCompletableFuture());
            await(CompletableFuture.allOf(tasks.toArray(CompletableFuture[]::new)));
            check(created.get() == 1 && loaded.get() == 1 && reads.get() == 0, "预热重复构造或执行了桥");
            check(number(await(read.call(null))) == 0 && !read.getDirtyMark().getAsBoolean(), "首读错误");
            signal.markDirty();
            check(read.getDirtyMark().getAsBoolean() && !other.getDirtyMark().getAsBoolean(), "独立签发共享脏标记");
            await(other.call(null));
            var input = number(7);
            check(number(await(handle.get("write", input))) == 7, "写入失败");
            input.put("value", 11L);
            check(other.getDirtyMark().getAsBoolean() && number(await(read.call(null))) == 7
                    && !read.getDirtyMark().getAsBoolean(), "变更通知、置净或快照隔离错误");
            check(number(await(server.call(bob, "test", null).get("read", null))) == 0
                    && number(await(server.call(system, "test", null).get("read", null))) == 0
                    && created.get() == 1 && loaded.get() == 3, "账号未隔离或未共用同一实例");
            check(server.call("test", null).getBridges().isEmpty()
                    && server.getRegistry().call("test", null).getBridges().isEmpty(), "无身份调用取得了系统授权");
            check(number(await(server.call(system, "test", null).get("write", number(3)))) == 3,
                    "服务端系统入口没有选中系统表");
            var newcomerId = UUID.randomUUID();
            PlayerIdentity newcomer = () -> newcomerId;
            var anonymous = server.call(newcomer, "test", null);
            check(await(anonymous.get("read", null)).values().isEmpty() && loaded.get() == 3,
                    "未建号查看资料时误读系统数据或装载了账号节点");
            check(!server.setAccount(newcomer, sys) && server.setAccount(newcomer, a)
                    && anonymous.getBridges().get("read").getDirtyMark().getAsBoolean()
                    && code(await(anonymous.get("read", null))).equals("REAPPLY"), "首次绑定已有账号未刷新");
            check(number(await(server.call(newcomer, "test", null).get("read", null))) == 7
                    && loaded.get() == 3 && !read.getDirtyMark().getAsBoolean(), "首次绑定创建了额外的账号或影响原玩家");
            check(number(await(client.getRegistry().call("test", null).get("read", null))) == 0
                    && created.get() == 2, "客户端未独立创建");
            check(number(await(handle.get("child", number(18)))) == 18, "子模块数据桥");
            check(code(await(handle.get("write", number(-1)))).equals("INVALID_INPUT"), "请求未验证");
            allow = false;
            check(code(await(handle.get("write", number(8)))).equals("REAPPLY"), "撤权后仍能写入");
            allow = true;
            var node = await(table.getDataNode("profile"));
            var invalid = table.bridges("profile", Profile.class).wrap("invalid", () -> true);
            check(code(await(invalid.call(null))).equals("INVALID_RESULT") && number(node.get().orElseThrow()) == 7,
                    "越权引用泄露或失败结果仍然提交了写入");
            expectInvalid(() -> node.putLocal("outside", new Object()));
            try {
                node.child("../another");
                throw new AssertionError("允许越界的子键");
            } catch (IllegalArgumentException expected) {}
            node.putConfig("user/settings.json", number(2));
            node.child("x/y").put(number(5));
            var revoked = node.child("remove");
            revoked.put(number(6));
            node.remove("remove");
            expectInvalid(() -> revoked.put(number(4)));
            check(node.childKeys().equals(java.util.Set.of("x/y")), "节点键被拆分");
            try {
                node.put(new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("ref", new Object())));
                throw new AssertionError("未拒绝不可编码字段");
            } catch (IllegalArgumentException expected) {}
            check(number(node.get().orElseThrow()) == 7, "失败更新破坏了原值");
            try {
                await(table.update("profile", number(-1)));
                throw new AssertionError("更新失败未传递");
            } catch (java.util.concurrent.ExecutionException expected) {}
            check(number(node.get().orElseThrow()) == 7, "加载更新未回滚");
            entered = new CompletableFuture<>();
            resume = new CompletableFuture<>();
            var delayed = handle.get("delay", number(88));
            await(entered);
            check(!table.release("profile") && number(node.get().orElseThrow()) == 7, "执行中释放或提前发布");
            check(server.setAccount(alice, b) && server.setAccount(alice, a), "切号失败");
            resume.complete(null);
            check(code(await(delayed)).equals("REAPPLY") && number(node.get().orElseThrow()) == 7
                    && code(await(read.call(null))).equals("REAPPLY"), "切回原账号后旧授权复活");
            check(table.release("profile") && !table.owns(node), "释放失败");
            expectInvalid(node::get);
            var restored = await(table.getDataNode("profile"));
            check(number(restored.get().orElseThrow()) == 7 && created.get() == 2, "分支释放未保留快照或重建了公共实例");
            await(table.update("profile", number(41)));
            server.save();
            var saved = world.save(new CompoundTag(), null);
            ServerAccountManager.Lifecycle.stop();
            ServerAccountManager.Lifecycle.start(null, WorldAccounts.read(saved, null), ignored -> {});
            var again = ServerAccountManager.getInstance();
            again.Load();
            check(again.getAccountUuid(alice).equals(a) && again.getSystemAccount().getAccount().equals(sys)
                    && again.getDataTable(a).getInstance().isEmpty(), "世界恢复提前加载或映射改变");
            var fresh = await(again.getDataTable(a).getDataNode("profile"));
            check(number(fresh.get().orElseThrow()) == 41 && number(fresh.getConfig("user/settings.json").orElseThrow()) == 2
                    && number(fresh.child("x/y").get().orElseThrow()) == 5 && fresh.local("runtime").isPresent(),
                    "账号数据未完整恢复");
            check(number(await(again.call(system, "test", null).get("read", null))) == 3, "系统表未恢复");
        } finally {
            ServerAccountManager.Lifecycle.stop();
            ClientManager.Lifecycle.stop();
        }
        System.out.println("AccountBridgeCheck passed: identity, grants, async rollback, dirty marks, release, world NBT");
    }

    static <T> T await(CompletionStage<T> result) throws Exception {
        return result.toCompletableFuture().get(10, TimeUnit.SECONDS);
    }
    static DataObject number(long n) { return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("value", n)); }
    static long number(DataObject data) { return data.get("value").orElseThrow().toJava(Long.class); }
    static String code(DataObject data) { return data.get("errorCode").orElseThrow().toJava(String.class); }
    static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
    static void expectInvalid(Runnable command) {
        try { command.run(); throw new AssertionError("失效入口仍可用"); }
        catch (IllegalStateException expected) {}
    }
}
