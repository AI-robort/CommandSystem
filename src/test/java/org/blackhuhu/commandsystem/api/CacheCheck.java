package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLPaths;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.database.command_system.CacheFiles;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.auto_register.command_system.CacheFilesImpl;
import org.blackhuhu.commandsystem.auto_register.command_system.CommandSystemImpl;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.DatabaseMethodRegister;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.cache.CacheImpl;
import org.blackhuhu.commandsystem.subsystem.database.client.ClientDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** 直接运行，所有磁盘成品只写到本次测试新建的临时目录。 */
public final class CacheCheck {
    private record Revision(long value) implements Stamp {
        @Override public boolean same(Stamp other) { return equals(other); }
    }

    private static final class Source implements Cache.PersistentSource<String> {
        final AtomicInteger loads = new AtomicInteger();
        final AtomicInteger fingerprints = new AtomicInteger();
        final CountDownLatch loading = new CountDownLatch(1);
        volatile CompletableFuture<String> pending;
        volatile long version = 1;
        volatile boolean valid = true;
        String key = "controlPack:example/source";
        String dependency = "child-a";

        @Override public String key() { return key; }
        @Override public String fingerprint(Stamp stamp) {
            fingerprints.incrementAndGet();
            return dependency + ":" + stamp.value();
        }

        @Override public Stamp stamp() {
            if (!valid) throw new IllegalStateException("来源已失效");
            return new Revision(version);
        }

        @Override public CompletionStage<String> load(Stamp expected) {
            loads.incrementAndGet();
            var result = pending;
            loading.countDown();
            return result != null ? result : CompletableFuture.completedFuture("data" + expected.value());
        }

        // 验证内存缓存按身份区分来源。
        @Override public boolean equals(Object other) { return other instanceof Source; }
        @Override public int hashCode() { return 0; }
    }

    private static final class Recipe implements Cache.PersistentBaker<String, String>, JavaDataCodec<String> {
        final AtomicInteger calls = new AtomicInteger();
        int format = 1;
        boolean rejectDecode;
        boolean rejectEncode;

        @Override public DataType productType() { return new DataType("test:recipe", format); }
        @Override public JavaDataCodec<String> codec() { return this; }
        @Override public Class<String> javaType() { return String.class; }

        @Override public String bake(String snapshot) {
            calls.incrementAndGet();
            return "result:" + snapshot;
        }

        @Override public byte[] encodeJava(String value) {
            if (rejectEncode) throw new IllegalArgumentException("模拟编码失败");
            return value.getBytes(StandardCharsets.UTF_8);
        }

        @Override public String decodeJava(byte[] bytes) {
            if (rejectDecode) throw new IllegalArgumentException("模拟解码失败");
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("command-system-cache-check-");
        try {
            concurrent(root.resolve("concurrent"));
            progress(root.resolve("progress"));
            stale(root.resolve("stale"));
            expiredDuringBake(root.resolve("expired"));
            persistence(root.resolve("persistent"));
            failure(root.resolve("failure"));
            close(root.resolve("closed"));
            databaseDirectories(root);
            System.out.println("CacheCheck passed");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static void progress(Path path) throws Exception {
        try (var cache = new CacheImpl(path)) {
            var a = new Source();
            var b = new Source();
            b.key = "controlPack:pages:a";
            a.pending = new CompletableFuture<>();
            b.pending = new CompletableFuture<>();
            var recipe = new Recipe();
            var signal = new DirtyMarkTransfer();
            var monitor = cache.monitor();
            check(monitor.read(signal).total() == 0 && !signal.isDirty(), "监听不能触发烘焙");
            check(cache.progress("controlPack").isEmpty(), "未发起烘焙时无进度");
            var first = cache.bake(a, recipe);
            var second = cache.bake(b, recipe);
            await(a.loading);
            await(b.loading);
            var joined = new CountDownLatch(1);
            var other = cache.observed(joined::countDown).bake(new Source(), new Recipe());
            await(joined);
            check(cache.progress("controlPack").orElseThrow().equals(new Bake.Progress(0, 2))
                    && cache.progress("command_system").isEmpty(), "不同产物按注册键计数，合并等待只算一次");
            var visible = monitor.read(signal);
            check(signal.markClean() && visible.total() == 2 && visible.completed() == 0
                    && visible.modules().equals(List.of("controlPack")), "合并等待不应重复通知实际进度");
            check(a.fingerprints.get() == 1 && b.fingerprints.get() == 1, "进度统计不额外查询指纹");
            a.pending.complete("data1");
            get(first);
            get(other);
            check(signal.markClean() && monitor.read(null).completed() == 1, "部分完成未通知");
            get(cache.bake(a, recipe));
            get(cache.bake(new Source(), new Recipe()));
            check(cache.progress("controlPack").orElseThrow().equals(new Bake.Progress(1, 2)),
                    "内存与本地命中均不增加进度总量");
            check(!signal.isDirty(), "缓存命中不应置脏进度");
            b.pending.completeExceptionally(new IOException("加载失败"));
            reject(second, IOException.class);
            check(cache.progress("controlPack").isEmpty(), "最后一项失败也要结束进度");
            var end = monitor.read(null);
            check(signal.markClean() && !end.running() && end.completed() == 2 && end.cycle() == visible.cycle(),
                    "失败项也要结束本轮计数");

            var valid = new AtomicBoolean(true);
            var c = new Source();
            c.pending = new CompletableFuture<>();
            var late = cache.observed(() -> {}, valid::get).bake(c, input -> input);
            await(c.loading);
            check(cache.progress("controlPack").orElseThrow().equals(new Bake.Progress(0, 1)),
                    "下一批独立计数，可定位的非持久化产物也显示进度");
            check(signal.markClean() && monitor.read(null).cycle() > end.cycle(), "新任务未开启新一轮");
            valid.set(false);
            monitor.invalidate();
            check(signal.markClean() && monitor.read(null).total() == 0, "绑定失效须撤下进度，不能显示完成");
            check(cache.progress("controlPack").isEmpty(), "绑定失效立即隐藏进度");
            c.pending.complete("late");
            reject(late, IllegalStateException.class);
            check(!signal.isDirty() && monitor.read(null).total() == 0, "旧请求恢复了失效进度");
        }
    }

    private static void expiredDuringBake(Path path) throws Exception {
        try (var cache = new CacheImpl(path)) {
            var valid = new AtomicBoolean(true);
            var started = new CountDownLatch(1);
            var resume = new CountDownLatch(1);
            var source = new Source();
            Cache.Baker<String, String> baker = input -> {
                started.countDown();
                await(resume);
                return input;
            };
            var previous = cache.observed(() -> {}, valid::get).bake(source, baker);
            await(started);
            var joined = new CountDownLatch(1);
            var misses = new AtomicInteger();
            var current = cache.observed(() -> {
                misses.incrementAndGet();
                joined.countDown();
            }).bake(source, baker);
            await(joined);
            valid.set(false);
            resume.countDown();
            reject(previous, IllegalStateException.class);
            check(get(current).equals("data1"), "合并等待后原绑定失效，仍可向有效调用方交付");
            check(misses.get() == 1, "失效重试不能被重复计入进度");
        }
    }

    private static void concurrent(Path path) throws Exception {
        try (var cache = new CacheImpl(path)) {
            var first = new Source();
            var second = new Source();
            first.pending = new CompletableFuture<>();
            var recipe = new Recipe();
            var joined = new CountDownLatch(3);
            var view = cache.observed(joined::countDown);
            var cancelled = view.bake(first, recipe);
            await(first.loading);
            var same = view.bake(first, recipe);
            var duplicate = view.bake(second, new Recipe());
            var raw = cache.read(first);
            await(joined);
            check(cancelled.toCompletableFuture().cancel(false), "单个调用可以取消等待");
            first.pending.complete("data1");
            check(get(same).equals("result:data1") && get(duplicate).equals("result:data1"), "共享同一烘焙");
            check(get(raw).equals("data1") && first.loads.get() == 1 && second.loads.get() == 0
                    && recipe.calls.get() == 1, "原文同版加载一次，成品跨实例合并");
            var hits = new AtomicInteger();
            get(cache.observed(hits::incrementAndGet).bake(first, recipe));
            check(hits.get() == 0 && recipe.calls.get() == 1, "内存命中不显示进度");
            get(cache.read(second));
            check(second.loads.get() == 1, "原始快照不按 equals 合并");
        }
    }

    private static void stale(Path path) throws Exception {
        try (var cache = new CacheImpl(path)) {
            var source = new Source();
            var recipe = new Recipe();
            var old = source.pending = new CompletableFuture<>();
            var waiting = cache.bake(source, recipe);
            await(source.loading);
            source.pending = null;
            source.version++;
            check(get(cache.bake(source, recipe)).equals("result:data2"), "不等待过期任务");
            old.complete("data1");
            reject(waiting, IllegalStateException.class);
            check(get(cache.bake(source, recipe)).equals("result:data2") && recipe.calls.get() == 1,
                    "迟到的旧版本不能覆盖新版本");
            source.valid = false;
            reject(cache.bake(source, recipe), IllegalStateException.class);

            var guarded = new Source();
            guarded.pending = new CompletableFuture<>();
            var valid = new AtomicBoolean(true);
            var restricted = cache.observed(() -> {}, valid::get);
            var previous = restricted.read(guarded);
            await(guarded.loading);
            var current = cache.read(guarded);
            valid.set(false);
            guarded.pending.complete("active");
            reject(previous, IllegalStateException.class);
            check(get(current).equals("active"), "旧绑定失效不污染有效等待者");
            reject(restricted.read(guarded), IllegalStateException.class);
        }
    }

    private static void persistence(Path path) throws Exception {
        try (var cache = new CacheImpl(path)) {
            get(cache.bake(new Source(), new Recipe()));
        }
        try (var cache = new CacheImpl(path)) {
            var source = new Source();
            var recipe = new Recipe();
            var misses = new AtomicInteger();
            var view = cache.observed(misses::incrementAndGet);
            var signal = new DirtyMarkTransfer();
            cache.monitor().read(signal);
            check(get(view.bake(source, recipe)).equals("result:data1") && misses.get() == 0 && !signal.isDirty()
                    && source.loads.get() == 0 && recipe.calls.get() == 0, "跨启动命中无需读原文、烘焙或显示进度");
            try (var files = Files.list(path)) {
                Path saved = files.findFirst().orElseThrow();
                Files.write(saved, new byte[]{1, 2, 3});
            }
            get(view.bake(new Source(), new Recipe()));
            check(misses.get() == 1, "损坏成品触发补烘");
            var incompatible = new Recipe();
            incompatible.rejectDecode = true;
            get(view.bake(new Source(), incompatible));
            check(misses.get() == 2, "解码失败触发补烘");
            var updated = new Source();
            updated.dependency = "child-b";
            get(view.bake(updated, recipe));
            var next = new Recipe();
            next.format = 2;
            get(view.bake(source, next));
            var changedPack = new Source();
            changedPack.key = "controlPack:other/source";
            get(view.bake(changedPack, recipe));
            check(misses.get() == 5, "依赖、产物格式及实际资源键独立判新");
        }
    }

    private static void failure(Path path) throws Exception {
        try (var cache = new CacheImpl(path)) {
            var source = new Source();
            var attempts = new AtomicInteger();
            Cache.Baker<String, String> flaky = input -> {
                if (attempts.incrementAndGet() == 1) throw new IOException("模拟烘焙失败");
                return input;
            };
            reject(cache.bake(source, flaky), IOException.class);
            check(get(cache.bake(source, flaky)).equals("data1") && source.loads.get() == 1,
                    "烘焙失败后能复用原文重试");
            var recipe = new Recipe();
            recipe.rejectEncode = true;
            get(cache.bake(source, recipe));
            check(get(cache.bake(source, recipe)).equals("result:data1") && recipe.calls.get() == 1,
                    "写入失败不影响内存命中");
        }
    }

    private static void close(Path path) throws Exception {
        var source = new Source();
        source.pending = new CompletableFuture<>();
        var cache = new CacheImpl(path);
        var job = cache.bake(source, new Recipe());
        await(source.loading);
        var signal = new DirtyMarkTransfer();
        check(cache.monitor().read(signal).running(), "关闭前遗漏在途任务");
        cache.close();
        cache.close();
        check(signal.isDirty() && cache.monitor().read(null).total() == 0, "关闭后残留 HUD 进度");
        check(cache.progress("controlPack").isEmpty(), "关闭后无遗留进度");
        reject(job, IllegalStateException.class);
        reject(cache.read(source), IllegalStateException.class);
        source.pending.complete("late");
        check(!Files.exists(path), "关闭后未完成的任务不得写盘");
    }

    /** FML 使用进程级游戏路径，本项最后运行，所有模拟游戏目录均由本次检查创建。 */
    private static void databaseDirectories(Path root) throws Exception {
        Path game = Files.createDirectory(root.resolve("game"));
        FMLPaths.loadAbsolutePaths(game);
        // 模拟连 FML 默认创建的 config 父目录也不存在的空实例。
        Files.delete(game.resolve("config"));
        var objects = DataObjectTypeRegister.builtins().create();
        DataObject empty = objects.builder().build();
        Path directory = game.resolve("config/command_system/cache");
        Path marker = directory.resolve("existing.txt");
        try (var database = new DatabaseRegistryImpl()) {
            var bridge = new DatabaseMethodRegister();
            AutoRegistry.scan(VersionRegistrationCheck.read(CommandSystemImpl.class, CacheFilesImpl.class),
                    Dist.CLIENT, "commandsystem", Map.of(RegisterDatabase.class.getName(), bridge,
                            RegisterFileMethod.class.getName(), bridge));
            bridge.install(Side.CLIENT, database);
            check(Files.notExists(directory), "登记阶段不能提前创建缓存目录");
            database.init(empty);
            check(Files.isDirectory(directory) && Files.isDirectory(directory.resolve("local"))
                    && Files.isDirectory(directory.resolve("client")) && Files.isDirectory(directory.resolve("server")),
                    "初始化应补齐缺失的父目录及固定缓存目录");
            var files = database.get(CommandSystemFiles.KEY, CommandSystemFiles.class).orElseThrow();
            check(!files.has(CacheFiles.KEY, CacheFiles.class), "普通调用者不能取得私有持久化模块");
            check(database.readFile("cache:local/test.bake", null).toCompletableFuture().isCompletedExceptionally(),
                    "cache 不能提供文件前缀");
            Files.delete(directory.resolve("client"));
            Files.writeString(marker, "keep");
            database.init(empty);
            check(Files.isDirectory(directory.resolve("client")) && Files.readString(marker).equals("keep"),
                    "再次初始化只补齐缺失的目录，不覆盖已有文件");
            checkProduct(database.cache(), directory.resolve("local"));
        }
        try (var reopened = new DatabaseRegistryImpl()) {
            reopened.init(empty);
            var source = new Source();
            var recipe = new Recipe();
            check(get(reopened.cache().bake(source, recipe)).equals("result:data1")
                    && source.loads.get() == 0 && recipe.calls.get() == 0, "重新打开数据库复用本地成品");
            check(Files.readString(marker).equals("keep"), "重新打开数据库保留缓存目录已有内容");
        }
        UUID player = UUID.randomUUID(), account = UUID.randomUUID();
        Path world = game.resolve("saves/demo");
        String scope = DatabasePaths.worldId(world);
        check(scope.equals(DatabasePaths.worldId(world.resolve(".")))
                && !scope.equals(DatabasePaths.worldId(world.resolveSibling("another"))), "按规范化存档路径隔离");
        try (var client = new ClientDatabaseRegistryImpl(objects, ignored -> {})) {
            client.init(empty);
            client.connect(DatabasePaths.clientCache().resolve(scope));
            client.receive(new DatabaseProtocol.Tag(account, 1).message(objects, "binding").build());
            checkProduct(client.cache(), directory.resolve("client").resolve(scope).resolve(account.toString()));
            client.disconnect();
            var recipe = new Recipe();
            get(client.cache().bake(new Source(), recipe));
            check(recipe.calls.get() == 0, "断连后重新使用配置目录下的本地缓存");
        }
        check(Files.notExists(game.resolve("cache/command_system")) && Files.notExists(world),
                "游戏根目录和存档中不生成旧缓存目录");

        Path serverGame = Files.createDirectory(root.resolve("server-game"));
        FMLPaths.loadAbsolutePaths(serverGame);
        try (var server = new ServerDatabaseRegistryImpl()) {
            server.init(empty);
            Path cache = serverGame.resolve("config/command_system/cache");
            check(Files.isDirectory(cache), "无账号的服务端也初始化缓存根目录");
            server.putAccount(account, empty.with("playerId", player).with("accountId", account));
            checkProduct(server.forPlayer(player).cache(), cache.resolve("server").resolve(account.toString()));
        }

        for (String name : new String[]{"command_system", "command_system/cache", "command_system/cache/client"}) {
            Path conflictGame = Files.createTempDirectory(root, "conflict-");
            FMLPaths.loadAbsolutePaths(conflictGame);
            Path conflict = conflictGame.resolve("config").resolve(name);
            Files.createDirectories(conflict.getParent());
            Files.writeString(conflict, "preserve");
            try (var database = new DatabaseRegistryImpl()) {
                try {
                    database.init(empty);
                    throw new AssertionError("普通文件占用目录时初始化应失败 " + name);
                } catch (IllegalStateException | UncheckedIOException expected) {
                    check(Files.readString(conflict).equals("preserve"), "目录冲突不得覆盖原文件 " + name);
                }
            }
        }
    }

    private static void checkProduct(Cache cache, Path directory) throws Exception {
        var recipe = new Recipe();
        get(cache.bake(new Source(), recipe));
        check(recipe.calls.get() == 1, "新范围不能复用其他范围的成品");
        try (var files = Files.list(directory)) {
            check(files.anyMatch(path -> Files.isRegularFile(path) && path.toString().endsWith(".bake")),
                    "缓存成品应写入 " + directory);
        }
    }

    private static <T> T get(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        check(latch.await(10, TimeUnit.SECONDS), "等待后台任务超时");
    }

    private static void reject(CompletionStage<?> stage, Class<? extends Throwable> type) throws Exception {
        try {
            get(stage);
        } catch (ExecutionException failure) {
            if (type.isInstance(failure.getCause())) return;
            throw failure;
        }
        throw new AssertionError("应拒绝请求 " + type.getName());
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
