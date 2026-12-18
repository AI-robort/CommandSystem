package org.blackhuhu.commandsystem.api;

import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.database.cache.CacheImpl;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;

import java.util.ArrayList;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromJava;

/** 用真实数据库和缓存检查实例烘焙。闸门分别控制计算结束与整个异步方法返回。 */
public final class DatabaseBakeCheck {
    private static final DataCodecRegistry CODEC = DataObjectTypeRegister.builtins().create();
    private static final DataObject EMPTY = new org.blackhuhu.commandsystem.util.data_object.DataObject();
    private static final AtomicInteger CREATED = new AtomicInteger();
    private static final AtomicInteger COMPUTED = new AtomicInteger();
    private static final AtomicInteger LOADED = new AtomicInteger();
    private static final CountDownLatch COMPUTING = new CountDownLatch(1);
    private static final CountDownLatch FINISH = new CountDownLatch(1);
    private static final CountDownLatch REBUILT = new CountDownLatch(1);

    private static final Cache.Source<Integer> SOURCE = new Cache.Source<>() {
        private final Stamp version = new ProducerStamp();
        @Override public Stamp stamp() { return version; }
        @Override public CompletionStage<Integer> load(Stamp expected) {
            LOADED.incrementAndGet();
            return CompletableFuture.completedFuture(21);
        }
    };

    private static final Cache.Baker<Integer, Integer> DOUBLE = value -> {
        COMPUTED.incrementAndGet();
        COMPUTING.countDown();
        check(FINISH.await(15, TimeUnit.SECONDS), "等待测试放行超时");
        return value * 2;
    };

    private static class Storage implements Module {
        final int id = CREATED.incrementAndGet();
        final AtomicInteger inits = new AtomicInteger();
        final AtomicInteger submitted = new AtomicInteger();
        final AtomicInteger failed = new AtomicInteger();
        final CompletableFuture<Integer> product = new CompletableFuture<>();
        final CompletableFuture<Void> done = new CompletableFuture<>();

        @Override public void init(DataObject data) { inits.incrementAndGet(); }
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
        @Override public boolean release(String key) { return false; }
        @Override public void saveOnRelease() {}

        DataObject identity(DataObject args) {
            check(inits.get() > 0, "读取发生在初始化前");
            return args.with("id", fromJava(CODEC, id));
        }

        @Bake
        private CompletionStage<Void> broken(Cache cache) {
            check(inits.get() > 0, "失败项也必须在初始化后调用");
            failed.incrementAndGet();
            return CompletableFuture.failedFuture(new IllegalStateException("预期的单项烘焙失败"));
        }

        @Bake
        private CompletionStage<Void> prepare(Cache cache) {
            check(inits.get() > 0, "烘焙发生在初始化前");
            submitted.incrementAndGet();
            if (id == 2) REBUILT.countDown();
            return cache.bake(SOURCE, DOUBLE).thenCompose(value -> {
                product.complete(value);
                return done;
            });
        }
    }

    private static final class Retry extends Storage {
        static final AtomicInteger attempts = new AtomicInteger();
        static final CompletableFuture<Retry> baked = new CompletableFuture<>();

        @Override public void init(DataObject data) {
            if (attempts.incrementAndGet() == 1) throw new IllegalStateException("预期的首次初始化失败");
            super.init(data);
        }

        @Bake
        private CompletionStage<Void> afterInit(Cache cache) {
            baked.complete(this);
            return CompletableFuture.completedFuture(null);
        }
    }

    public static void main(String[] args) throws Exception {
        try (var database = new DatabaseRegistryImpl()) {
            var resolved = new AtomicInteger();
            database.registerDatabaseMethod("unused", () -> {
                throw new AssertionError("不应解析未访问的模块类型");
            });
            database.registerDatabaseMethod("asset", () -> {
                resolved.incrementAndGet();
                return Storage.class;
            });
            database.registerDataGetter("asset:id", Storage::identity);
            database.init(EMPTY);
            var cache = database.cache();
            var monitor = ((CacheImpl) cache).monitor();
            var signal = new DirtyMarkTransfer();
            check(monitor.read(signal).total() == 0, "监听不能构造未加载的存储");
            check(database.bakeProgress("unused").isEmpty() && database.bakeProgress("asset").isEmpty(),
                    "尚未访问的模块不应有进度");
            check(resolved.get() == 0 && CREATED.get() == 0, "登记、初始化、查询缓存和进度都应保持懒加载");

            concurrentAccess(database);
            Storage first = (Storage) database.get("asset", Module.class).orElseThrow();
            try {
                check(CREATED.get() == 1 && first.inits.get() == 1, "并发首次访问只创建并初始化一个实例");
                check(COMPUTING.await(10, TimeUnit.SECONDS), "预期至少一项实际烘焙");
                await(() -> database.bakeProgress("asset").equals(Optional.of(new Bake.Progress(1, 2))),
                        "单项失败应计入进度，不影响其余任务");
                var status = monitor.read(null);
                check(signal.isDirty() && status.running() && status.completed() == 1 && status.total() == 2
                        && status.modules().equals(java.util.List.of("asset")), "应按声明计数，不能再叠加内部计算");
                check(!database.release("asset"), "计算中不允许释放");
                var shared = cache.bake(SOURCE, DOUBLE);
                FINISH.countDown();
                check(shared.toCompletableFuture().get(10, TimeUnit.SECONDS) == 42, "正常请求和自动烘焙共用成品");
                check(first.product.get(10, TimeUnit.SECONDS) == 42, "单项失败不影响其他成品");
                check(!database.release("asset"), "方法返回的阶段未结束时仍占用句柄");
                database.init(EMPTY);
                check(first.inits.get() == 2, "原实例接收刷新快照");
            } finally {
                FINISH.countDown();
                first.done.complete(null);
            }
            await(() -> database.bakeProgress("asset").isEmpty(), "烘焙结束后应隐藏进度");
            check(database.get("asset", Module.class).orElseThrow() == first, "刷新保留原实例");
            await(() -> database.release("asset"), "所有阶段结束后可释放实例");
            verifyOnce(first);
            var end = monitor.read(null);
            check(!end.running() && end.total() == 2 && end.completed() == 2, "计算结束未交付完整快照");
            signal.markClean();

            int id = Math.toIntExact(database.read("asset:id", EMPTY).toCompletableFuture().get(10, TimeUnit.SECONDS).get("id").orElseThrow().toJava(Long.class));
            check(id == 2 && CREATED.get() == 2, "只通过 read 也能重建存储");
            check(REBUILT.await(10, TimeUnit.SECONDS), "read 首次命中重建实例也必须发起烘焙");
            Storage next = (Storage) database.get("asset", Module.class).orElseThrow();
            try {
                check(next.product.get(10, TimeUnit.SECONDS) == 42, "重建后应取得同版成品");
                check(database.bakeProgress("asset").isEmpty(), "缓存命中时即使阶段尚未完成也不显示进度");
                check(LOADED.get() == 1 && COMPUTED.get() == 1, "同版重建不能重复加载或计算");
                check(!signal.isDirty() && end.equals(monitor.read(null)), "整批命中缓存也触发了 HUD");
            } finally {
                next.done.complete(null);
            }
            await(() -> database.release("asset"), "重建实例也应正常释放");
            verifyOnce(next);
            database.registerDatabaseMethod("retry", () -> Retry.class);
            try {
                database.get("retry", Module.class);
                throw new AssertionError("首次初始化应失败");
            } catch (IllegalStateException expected) {
                check(!Retry.baked.isDone() && database.bakeProgress("retry").isEmpty(),
                        "初始化失败不能调度烘焙");
            }
            var recovered = database.get("retry", Module.class).orElseThrow();
            check(Retry.baked.get(10, TimeUnit.SECONDS) == recovered, "只有成功重建的实例能触发烘焙");
            await(() -> database.release("retry"), "重试烘焙完成可释放");
        } finally {
            FINISH.countDown();
        }
        System.out.println("DatabaseBakeCheck OK");
    }

    private static void concurrentAccess(DatabaseRegistryImpl database) throws Exception {
        int count = 12;
        var barrier = new CyclicBarrier(count);
        var ids = new ArrayList<Future<Integer>>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < count; i++) {
                boolean direct = i % 2 == 0;
                ids.add(pool.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    if (direct) return ((Storage) database.get("asset", Module.class).orElseThrow()).id;
                    return Math.toIntExact(database.read("asset:id", EMPTY).toCompletableFuture().get(10, TimeUnit.SECONDS).get("id").orElseThrow().toJava(Long.class));
                }));
            }
            for (var id : ids) check(id.get(10, TimeUnit.SECONDS) == 1, "并发 get/read 应返回同一个实例");
        }
    }

    private static void verifyOnce(Storage storage) {
        check(storage.submitted.get() == 1 && storage.failed.get() == 1, "同一实例的每个烘焙方法只调用一次");
    }

    private static void await(BooleanSupplier condition, String message) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            check(System.nanoTime() < deadline, message);
            Thread.sleep(5);
        }
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }
}
