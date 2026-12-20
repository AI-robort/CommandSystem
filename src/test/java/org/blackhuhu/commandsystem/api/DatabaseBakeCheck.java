package org.blackhuhu.commandsystem.api;

import net.neoforged.fml.util.thread.SidedThreadGroups;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.handle.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.registry.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity.PlayerIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.ServerFixture;
import org.blackhuhu.commandsystem.database.server.AccountSavedData;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs;
import org.blackhuhu.commandsystem.util.infrastructure.file_watch.FileWatchServiceImpl;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.blackhuhu.commandsystem.api.DatabaseCheck.*;

final class DatabaseBakeCheck {
    private static final AtomicInteger shared = new AtomicInteger();
    private static final AtomicInteger personal = new AtomicInteger();
    private static final AtomicInteger local = new AtomicInteger();
    private static volatile CompletableFuture<DataObject> paused;
    private static volatile boolean access = true;
    static Path source;

    @Version("1") @RegisterDatabase("baking")
    static class Baking extends DatabaseCheck.Profile {
        CompletionStage<DataObject> catalog(DataObject args) {
            if (args != null) return CompletableFuture.completedFuture(args);
            int number = shared.incrementAndGet();
            var wait = paused;
            if (wait != null) return wait;
            return CompletableFuture.completedFuture(object("name", "v" + number));
        }
    }

    @Version("1") @RegisterDataHandle("catalog")
    static class Catalog {
        @Bake(shared = true)
        static DataHandle getHandle(DataTable table, String key, DataObject request) {
            var factory = table.bridges("baking", Baking.class);
            return table.handle(Map.of("items", factory.wrap(Baking::catalog, () -> access)));
        }
    }

    @Version("1") @RegisterDataHandle("private")
    static class Personal {
        @Bake
        static DataHandle getHandle(DataTable table, String key, DataObject request) {
            return table.handle(Map.of("items", table.bridges("baking", Baking.class)
                    .wrap((s, args) -> CompletableFuture.completedFuture(object("number",
                            (long) personal.incrementAndGet())), () -> true)));
        }
    }

    @Version("1") @RegisterDataHandle("runtime")
    static class RuntimeData {
        @Bake
        static DataHandle getHandle(DataTable table, String key, DataObject request) {
            return table.handle(Map.of("items", table.bridges("baking", Baking.class)
                    .wrap((s, args) -> {
                        local.incrementAndGet();
                        var value = BuiltinCodecs.fromMap(DataObjectTypeRegister.shared(),
                                Map.of("rows", List.of(Map.of("child", "ok"))));
                        var row = (ValueContainer) value.get("rows").orElseThrow().toJava(List.class).getFirst();
                        row.toJava(DataObject.class).put("local", new Object());
                        return CompletableFuture.completedFuture(value);
                    }, () -> true)));
        }
    }

    @Version("1") @RegisterDataHandle("file")
    static class FileData {
        @Bake
        static DataHandle getHandle(DataTable table, String key, DataObject request) {
            return table.handle(Map.of("items", table.bridges("baking", Baking.class).source(source)
                    .wrap((s, args) -> CompletableFuture.supplyAsync(() -> {
                        try {
                            return object("name", Files.readString(source));
                        } catch (java.io.IOException error) {
                            return object("errorCode", "READ_FAILED");
                        }
                    }), () -> true)));
        }
    }

    static void run(DataFileReader files) throws Exception {
        Path cache = Files.createTempDirectory("bake-check-");
        source = Files.writeString(cache.resolve("input.txt"), "alpha");
        var saved = new AccountSavedData();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        PlayerIdentity first = () -> a, second = () -> b;
        try (var watcher = new FileWatchServiceImpl(SidedThreadGroups.SERVER)) {
            watcher.start();
            ServerFixture.start(saved, cache, files, watcher);
            try {
                var server = ServerAccountManager.getInstance();
                server.createAccount(first);
                server.createAccount(second);
                await(ServerFixture.bake());
                check(shared.get() == 1 && personal.get() == 1 && local.get() == 1, "集中烘焙调用无参读取");
                var one = server.call(first, "catalog", null);
                var two = server.call(second, "catalog", null);
                check(text(await(one.get("items", null)), "name").equals("v1") && shared.get() == 1, "复用系统通用成品");
                check(text(await(one.get("items", object("name", "arg"))), "name").equals("arg"), "参数不复用无参结果");
                var p1 = server.call(first, "private", null);
                var p2 = server.call(second, "private", null);
                DataObject savedItem = await(p1.get("items", null));
                await(p2.get("items", null));
                check(personal.get() == 3, "系统和两个玩家分开保存");
                savedItem.put("number", 999L);
                var runtime = server.call(first, "runtime", null);
                for (int i = 0; i < 2; i++) {
                    var rows = await(runtime.get("items", null)).get("rows").orElseThrow().toJava(List.class);
                    check(((ValueContainer) rows.getFirst()).toJava(DataObject.class).get("local").isPresent(),
                            "运行期引用保留在本地结果");
                }
                check(local.get() == 3, "列表深处含未注册引用，整份不缓存");
                await(ServerFixture.worker().flush());
                check(ServerFixture.worker().current().isEmpty(), "烘焙空闲状态");
                access = false;
                check(code(await(one.get("items", null))).equals("REAPPLY"), "复用缓存前复核权限");
                access = true;
                paused = new CompletableFuture<>();
                server.getDataTable(server.getAccountUuid(first)).markDirty("baking");
                var read1 = one.get("items", null);
                var read2 = two.get("items", null);
                until(() -> shared.get() == 2);
                check(ServerFixture.worker().current().isPresent(), "后台任务可见");
                var outdated = paused;
                paused = null;
                server.getDataTable(server.getAccountUuid(second)).markDirty("baking");
                outdated.complete(object("name", "expired"));
                check(text(await(read1), "name").equals("v3") && text(await(read2), "name").equals("v3")
                        && shared.get() == 3, "同版本去重，过期任务两位等待者都取得新结果");
                await(p1.get("items", null));
                await(ServerFixture.worker().flush());
                int before = personal.get();
                DataObject original = await(p1.get("items", null));
                original.put("number", 999L);
                check(personal.get() == before, "内存命中");
            } finally {
                ServerFixture.stop();
            }
            int count = personal.get();
            ServerFixture.start(saved, cache, files, watcher);
            try {
                var server = ServerAccountManager.getInstance();
                var item = await(server.call(first, "private", null).get("items", null));
                check(item.get("number").orElseThrow().toJava(Long.class) != 999L && count == personal.get(),
                        "重启从磁盘读出未受调用方修改的快照");
                var file = server.call(first, "file", null).getBridges().get("items");
                check(text(await(file.call(null)), "name").equals("alpha"), "文件初值");
                Files.writeString(source, "beta");
                until(file.getDirtyMark());
                check(text(await(file.call(null)), "name").equals("beta"), "公共监听置脏再烘焙");
                Files.delete(source);
                check(code(await(file.call(null))).equals("FILE_NOT_FOUND") && file.getDirtyMark().getAsBoolean(),
                        "删除源文件不返回旧成品");
                await(server.call(first, "private", null).get("items", null));
            } finally {
                ServerFixture.stop();
            }
            ServerFixture.start(saved, cache, files, watcher);
            try {
                var server = ServerAccountManager.getInstance();
                int before = personal.get();
                await(server.getDataTable(server.getAccountUuid(first)).update("baking", object("name", "changed")));
                await(server.call(first, "private", null).get("items", null));
                check(personal.get() == before + 1, "重启后先更新再签发，不得读取旧磁盘成品");
            } finally {
                ServerFixture.stop();
            }
        }
        Files.writeString(source, "before-restart");
        for (var content : List.of("before-restart", "after-restart")) {
            if (content.equals("after-restart")) {
                Files.writeString(source, content);
                Files.setLastModifiedTime(source, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() + 3000));
            }
            try (var watcher = new FileWatchServiceImpl(SidedThreadGroups.SERVER)) {
                watcher.start();
                ServerFixture.start(saved, cache, files, watcher);
                try {
                    var read = ServerAccountManager.getInstance().call(first, "file", null);
                    check(text(await(read.get("items", null)), "name").equals(content), "离线修改较新的文件需要重新烘焙");
                } finally {
                    ServerFixture.stop();
                }
            }
        }
        System.out.println("DatabaseBakeCheck passed");
    }

    static void until(BooleanSupplier condition) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > until) throw new AssertionError("等待状态变化超时");
            Thread.sleep(10);
        }
    }
}
