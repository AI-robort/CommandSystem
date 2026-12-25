package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.database.cache.BakeFunction;
import org.blackhuhu.commandsystem.api.database.cache.BakePort;
import org.blackhuhu.commandsystem.api.database.cache.BakeService;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.subsystem.file_save.RegisterFileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.Bake;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.backend.ClientBackend;
import org.blackhuhu.commandsystem.backend.ServerBackend;
import org.blackhuhu.commandsystem.backend.bake.BakeBackendImpl;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.util.Side;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** 通过两个管理器的只读接口提交。所有等待均在测试线程，不阻塞烘焙队列等自己。 */
public final class BakeQueueCheck {
    private static final CountDownLatch writing = new CountDownLatch(1);
    private static final CountDownLatch allowWrite = new CountDownLatch(1);
    private static final AtomicInteger constructed = new AtomicInteger();

    static class Base implements DataStorage {
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    }

    @Version("1") @RegisterDatabase("root_file")
    static class Root extends Base implements BakeFunction {
        int init, checks, other, writes;
        boolean valid;
        volatile boolean released;
        Thread worker;

        Root() { constructed.incrementAndGet(); }
        @Override public void init(DataObject data) { init++; }
        @Override public void saveOnRelease() { released = true; }

        @Override @Bake public void bake(BakePort port) {
            check(init == 1 && !released, "存储的生命周期错误");
            checks++;
            worker = Thread.currentThread();
            if (!valid) port.submit(p -> {
                check(p == port && Thread.currentThread() == worker, "生成函数未沿用本端口和线程");
                p.submit(this::write);
            });
        }

        private void write(BakePort port) {
            check(Thread.currentThread() == worker, "后续函数更换了线程");
            if (Side.current() == Side.SERVER) {
                writing.countDown();
                await(allowWrite);
            }
            writes++;
            valid = true;
        }

        @Bake private void another(BakePort port) { other++; }
    }

    @Version("1") @RegisterFileModule(value = "child", side = Side.SERVER)
    static class Child extends Base implements FileModule {
        int calls;
        @Override public Optional<File> resolve(String path) { return Optional.empty(); }
        @Bake private void checkFile(BakePort port) {
            port.submit(p -> {
                check(p == port && Side.current() == Side.SERVER, "文件子模块收到其他端口");
                calls++;
            });
        }
    }

    static class Unused extends Base {
        Unused() { throw new AssertionError("烘焙构造了没有入口的存储"); }
    }

    static class Failing extends Base implements BakeFunction {
        int attempts;
        @Override public void bake(BakePort port) {
            if (++attempts == 1) throw new IllegalArgumentException("expected check failure");
            if (attempts == 2) port.submit(p -> { throw new IllegalStateException("expected write failure"); });
        }
    }

    static class Later extends Base implements BakeFunction {
        int calls;
        @Override public void bake(BakePort port) { port.submit(p -> calls++); }
    }

    public static void main(String[] args) throws Exception {
        var rules = RegistryScan.rules();
        RegistryScan.scan(VersionRegistrationCheck.read(Root.class, Child.class, BakeBackendImpl.class), Dist.CLIENT, "bake", rules);
        RegistryScan.registerMembers(rules, Dist.CLIENT);
        ClientManager.Lifecycle.start();
        ServerAccountManager.Lifecycle.start();
        ClientBackend.Lifecycle.start(Runnable::run, System::nanoTime);
        ServerBackend.Lifecycle.start(Runnable::run, System::nanoTime);
        try {
            var server = ServerAccountManager.getInstance();
            var client = ClientManager.getInstance();
            BakeService service = server.getBake();
            check(service == server.getBake() && service != client.getBake(), "烘焙实例未按管理器隔离");
            server.registerStorage("unused", Unused.class);
            server.registerFactory("factory", Unused::new);
            Thread worker = direct(service);
            check(constructed.get() == 0, "注册或直接提交不能触发全表烘焙");

            var result = service.bake().toCompletableFuture();
            await(writing);
            try {
                check(!result.isDone(), "本轮生成函数还未结束就报告完成");
                var canceled = service.bake().toCompletableFuture();
                check(canceled.cancel(false), "排队中的检查未能独立取消等待");
                await(client.getBake().bake());
                var other = (Root) client.storages().get(List.of("root_file")).get();
                check(other.worker != worker && other.writes == 1 && other.checks == 1, "双端互相阻塞或重复触发");
                check(thread(client.getBake(), Side.CLIENT) == other.worker, "客户端线程不一致");
            } finally {
                allowWrite.countDown();
            }
            await(result);
            // 取消等待没有撤回已受理的第二轮检查，按顺序再提交一次以确认队列仍可用。
            await(service.bake());
            Root root = (Root) server.storages().get(List.of("root_file")).get();
            Child child = (Child) server.storages().get(List.of("root_file", "child")).get();
            check(root.checks == 3 && root.other == 3 && root.writes == 1 && child.calls == 3 && root.worker == worker,
                    "遗漏或重复执行接口、注解、子项或生成函数");
            check(constructed.get() == 2 && root.init == 1,
                    "有效成品重复生成，或未复用实例");

            server.registerStorage("failure", Failing.class);
            server.registerStorage("later", Later.class);
            failure(service.bake(), IllegalArgumentException.class);
            failure(service.bake(), IllegalStateException.class);
            await(service.bake());
            check(((Later) server.storages().get(List.of("later")).get()).calls == 3,
                    "单项失败中断了独立烘焙，或无法重试");

            drain(service, root);
            check(thread(client.getBake(), Side.CLIENT) != worker, "服务端停止影响了客户端");
            ServerAccountManager.Lifecycle.start();
            ServerBackend.Lifecycle.start(Runnable::run, System::nanoTime);
            var next = ServerAccountManager.getInstance().getBake();
            check(next != service && thread(next, Side.SERVER) != worker, "新世界复用了旧端口或旧线程");
            await(next.bake());
            check(constructed.get() == 3, "重开世界未创建新的存储实例");
        } finally {
            allowWrite.countDown();
            ServerBackend.Lifecycle.stop();
            ClientBackend.Lifecycle.stop();
            ServerAccountManager.Lifecycle.stop();
            ClientManager.Lifecycle.stop();
        }
        System.out.println("BakeQueueCheck passed: FIFO, side isolation, nested submissions, reuse, retry, drain, restart");
    }

    private static Thread direct(BakeService service) throws Exception {
        Thread worker = thread(service, Side.SERVER);
        var guarded = new CompletableFuture<Boolean>();
        service.submit(port -> {
            try {
                ServerBackend.Lifecycle.stop();
                guarded.complete(false);
            } catch (IllegalStateException expected) {
                guarded.complete(true);
            }
        });
        check(await(guarded) && ServerAccountManager.getInstance().getBake() == service,
                "工作线程试图等待自身退出时不应撤下管理器");
        var order = new ArrayList<Integer>();
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var end = new CompletableFuture<Void>();
        service.submit(port -> {
            started.countDown();
            await(release);
            order.add(1);
            port.submit(p -> { order.add(3); end.complete(null); });
        });
        try {
            await(started);
            service.submit(port -> order.add(2));
        } finally {
            release.countDown();
        }
        await(end);
        check(order.equals(List.of(1, 2, 3)), "提交顺序错误或重入执行");
        var count = new AtomicInteger();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 64; i++) {
                pool.submit(() -> service.submit(port -> {
                    if (port == service && Thread.currentThread() == worker) count.incrementAndGet();
                }));
            }
        }
        service.submit(port -> { throw new IllegalStateException("expected direct failure"); });
        check(thread(service, Side.SERVER) == worker && count.get() == 64, "并发提交丢失或异常后线程退出");
        return worker;
    }

    private static Thread thread(BakeService service, Side side) throws Exception {
        var future = new CompletableFuture<Thread>();
        service.submit(port -> {
            if (port == service && Side.current() == side) future.complete(Thread.currentThread());
            else future.completeExceptionally(new AssertionError("端口或逻辑端错误"));
        });
        var worker = await(future);
        check(worker != Thread.currentThread(), "在调用线程执行了烘焙");
        return worker;
    }

    private static void drain(BakeService service, Root root) throws Exception {
        var entered = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var writes = new AtomicInteger();
        service.submit(p -> { entered.countDown(); await(finish); });
        await(entered);
        BakeFunction write = p -> { if (!root.released) writes.incrementAndGet(); };
        service.submit(write);
        var stopping = CompletableFuture.supplyAsync(() -> {
            Thread.currentThread().interrupt();
            ServerBackend.Lifecycle.stop();
            ServerAccountManager.Lifecycle.stop();
            return Thread.currentThread().isInterrupted();
        }, Thread::startVirtualThread);
        int accepted = 1;
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (true) {
                try {
                    service.submit(write);
                    accepted++;
                } catch (RejectedExecutionException closed) {
                    break;
                }
                check(System.nanoTime() < deadline, "停服后仍接收新提交");
                Thread.sleep(1);
            }
            check(!stopping.isDone() && !root.released, "关闭未等已受理的写入");
        } finally {
            finish.countDown();
        }
        check(await(stopping) && root.released && writes.get() == accepted, "已受理写入丢失、提前释放或未恢复中断状态");
        failure(service.bake(), RejectedExecutionException.class);
        try {
            service.submit(write);
            throw new AssertionError("旧端口仍可使用");
        } catch (RejectedExecutionException expected) {}
    }

    private static void failure(CompletionStage<Void> stage, Class<? extends Throwable> expected) throws Exception {
        try {
            await(stage);
            throw new AssertionError("未报告烘焙异常");
        } catch (ExecutionException error) {
            check(expected.isInstance(error.getCause()), "错误的烘焙异常 " + error);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            check(latch.await(10, TimeUnit.SECONDS), "等待烘焙回调超时");
        } catch (InterruptedException interrupted) {
            throw new AssertionError(interrupted);
        }
    }

    private static <T> T await(CompletionStage<T> result) throws Exception {
        return result.toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
