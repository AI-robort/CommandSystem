package org.blackhuhu.commandsystem.api;

import net.minecraft.nbt.CompoundTag;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLPaths;
import org.blackhuhu.commandsystem.api.database.cache.BakeFunction;
import org.blackhuhu.commandsystem.api.database.cache.BakePort;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.storage.StorageChanges;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.Bake;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.backend.ClientBackend;
import org.blackhuhu.commandsystem.backend.ServerBackend;
import org.blackhuhu.commandsystem.backend.bake.BakeBackendImpl;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.file.build;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.server.WorldAccounts;
import org.blackhuhu.commandsystem.event.TestFileServices;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.blackhuhu.commandsystem.api.AccountBridgeCheck.*;

public final class DirtyDataCheck {
    private static Path source, dependency, output, catalog, nextDependency;
    private static final AtomicInteger writes = new AtomicInteger();
    private static volatile CountDownLatch started, proceed;
    private static volatile boolean fail;
    private static volatile boolean useAlternate;

    static class Base implements DataStorage {
        StorageChanges changes;
        @Override public void init(DataObject shared) {
            changes = shared.get(CHANGES).orElseThrow().toJava(StorageChanges.class);
        }
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public void update(DataNode node, DataObject data) {
            if (data != null) node.putLocal("input", data);
        }
    }

    @Version("1") @RegisterDatabase("model")
    public static class Model extends Base implements BakeFunction {
        final AtomicInteger checks = new AtomicInteger(), other = new AtomicInteger();
        @Override public void bake(BakePort port) {
            checks.incrementAndGet();
            changes.watchBake(port, source, output, this::generate, useAlternate ? nextDependency : dependency);
        }

        @Bake void unrelated(BakePort port) { other.incrementAndGet(); }

        private void generate(BakePort port) {
            int n = writes.incrementAndGet();
            try {
                String keys = Files.readString(source) + Files.readString(useAlternate ? nextDependency : dependency);
                var latch = started;
                if (latch != null) {
                    latch.countDown();
                    check(proceed.await(5, TimeUnit.SECONDS), "生成期间的测试变更未到达");
                }
                Files.writeString(output, fail ? "partial" : keys + "-" + n);
                if (fail) throw new IllegalStateException("expected interrupted bake");
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            } catch (InterruptedException failure) {
                throw new AssertionError(failure);
            }
        }
    }

    @Version("1") @RegisterDatabase("catalog")
    public static class Catalog extends Base implements BakeFunction {
        final AtomicInteger checks = new AtomicInteger();
        @Override public void init(DataObject shared) {
            super.init(shared);
            changes.watchResources();
            changes.watchFile(catalog);
        }
        @Override public void bake(BakePort port) { checks.incrementAndGet(); }
    }

    public static void main(String[] args) throws Exception {
        FMLPaths.loadAbsolutePaths(Files.createTempDirectory("commandsystem-watched-bakes-"));
        var config = FMLPaths.CONFIGDIR.get();
        source = Files.writeString(config.resolve("source.txt"), "A");
        dependency = Files.writeString(config.resolve("dependency.txt"), "1");
        nextDependency = Files.writeString(config.resolve("alternate.txt"), "2");
        catalog = Files.writeString(config.resolve("catalog.txt"), "0");
        output = build.BAKE.resolve(config).resolve("nested/result.txt");
        var rules = RegistryScan.rules();
        RegistryScan.scan(VersionRegistrationCheck.read(Model.class, Catalog.class, BakeBackendImpl.class), Dist.CLIENT, "dirty", rules);
        RegistryScan.registerMembers(rules, Dist.CLIENT);
        var services = new TestFileServices();
        try (services) {
            var world = new WorldAccounts();
            ServerAccountManager.Lifecycle.start(null, world, ignored -> {});
            ClientManager.Lifecycle.start();
            ClientBackend.Lifecycle.start(Runnable::run, System::nanoTime);
            ServerBackend.Lifecycle.start(Runnable::run, System::nanoTime);
            try {
                var server = ServerAccountManager.getInstance();
                server.createAccount(alice);
                server.createAccount(bob);
                var a = server.getDataTable(server.getAccountUuid(alice));
                var b = server.getDataTable(server.getAccountUuid(bob));
                dynamic(world, a, b);
                watch(a, b);
                chain();
                sharedProduct(a);
            } finally {
                if (proceed != null) proceed.countDown();
                ClientBackend.Lifecycle.stop();
                ServerBackend.Lifecycle.stop();
                ClientManager.Lifecycle.stop();
                ServerAccountManager.Lifecycle.stop();
            }
        }
        System.out.println("DirtyDataCheck passed: isolated accounts, shared changes, resource reload, dependency swap, "
                + "external edits, failure recovery, concurrent publication, dependency chain, cycle rejection, no self-trigger loop");
    }

    private static PermissionBridge reader(DataTable table, String key) {
        return table.bridges(key, DataStorage.class).wrap((store, view, input) ->
                CompletableFuture.completedFuture(number(1)), () -> true);
    }

    private static void dynamic(WorldAccounts world, DataTable a, DataTable b) throws Exception {
        var one = reader(a, "model");
        var two = reader(b, "model");
        var local = reader(ClientManager.getInstance().getPlayerAccount(), "model");
        var separate = reader(a, "catalog");
        clean(one, two, local, separate);
        world.save(new CompoundTag(), null);
        check(!world.isDirty(), "基线保存失败");
        await(a.update("model", number(2)));
        check(dirty(one) && !dirty(two) && !dirty(local) && !world.isDirty(), "运行态更新引起串号或世界保存");
        clean(one);
        var node = await(a.getDataNode("model"));
        node.put("item", number(7));
        check(world.isDirty() && dirty(one) && !dirty(two), "子节点更新未单独通知当前账号");
        clean(one);
        node.remove("item");
        check(dirty(one) && !dirty(two), "删除没有通知父层");
        clean(one);
        world.save(new CompoundTag(), null);
        a.markSharedDirty("model");
        check(dirty(one) && dirty(two) && !dirty(local) && !dirty(separate) && !world.isDirty(), "公共变化范围不正确");
        clean(one, two);
        var model = (Model) await(a.getDataStorage("model"));
        var dependent = a.bridges("catalog", Catalog.class).wrap((store, view, input, mark) -> {
            model.changes.watch(mark);
            return CompletableFuture.completedFuture(number(1));
        }, () -> true);
        clean(dependent);
        model.changes.markDirty();
        check(dirty(one) && dirty(two) && dirty(dependent) && !dirty(separate), "共享实例通知遗漏或波及无关读取者");
        clean(one, two);
        var tx = a.bridges("model", Model.class).wrap((store, view, input) -> {
            view.markSharedDirty("model");
            return CompletableFuture.completedFuture(input);
        }, () -> true);
        await(tx.call(IssuedHandle.error("ROLLBACK")));
        check(!dirty(one) && !dirty(two), "失败操作发出了公共通知");
        await(tx.call(number(1)));
        check(dirty(one) && dirty(two), "成功操作未提交公共通知");
        clean(one, two);
        var delayed = new CompletableFuture<DataObject>();
        var pending = a.bridges("model", Model.class).wrap((store, view, input) -> delayed, () -> true);
        var answer = pending.call(null);
        model.changes.markDirty();
        delayed.complete(number(8));
        check(dirty(pending) && code(await(answer)).equals("REAPPLY"), "迟到的旧版本被交付或意外置净");
        Files.writeString(catalog, "1");
        until(() -> dirty(separate), "公共文件修改未置脏");
        clean(separate, one, two);
        var index = (Catalog) await(a.getDataStorage("catalog"));
        ServerAccountManager.Lifecycle.resourcesChanged();
        until(() -> dirty(separate) && index.checks.get() == 1, "资源重载未重查声明依赖的存储");
        check(model.checks.get() == 0 && !dirty(one) && !dirty(two), "资源重载影响无关存储");
    }

    private static void watch(DataTable a, DataTable b) throws Exception {
        var service = ServerAccountManager.getInstance().getBake();
        var model = (Model) await(a.getDataStorage("model"));
        await(service.bake());
        expectContent("A1-1");
        stable(1);
        check(model.checks.get() == 1, "框架自己的文件事件触发了第二轮检查");
        var one = reader(a, "model");
        var two = reader(b, "model");
        clean(one, two);
        Files.setLastModifiedTime(output, FileTime.fromMillis(System.currentTimeMillis() + 5000));
        stable(1);
        check(!dirty(one) && !dirty(two), "只改成品时间戳导致误报");
        Files.writeString(output, "external");
        expectContent("A1-2");
        until(() -> dirty(one) && dirty(two), "外部篡改未通知所有账号");
        stable(2);
        clean(one, two);
        Files.delete(output);
        expectContent("A1-3");
        Files.writeString(source, "B");
        expectContent("B1-4");
        Files.writeString(dependency, "9");
        expectContent("B9-5");
        stable(5);
        check(model.other.get() == 1, "文件变化导致同类所有烘焙入口被重跑");
        clean(one, two);
        Files.delete(source);
        until(() -> dirty(one) && dirty(two), "原文件删除没有通知");
        stable(5);
        Files.writeString(source, "C");
        expectContent("C9-6");

        fail = true;
        Files.writeString(source, "D");
        until(() -> writes.get() == 7, "失败用例没有开始");
        stable(7);
        check(Files.readString(output).equals("C9-6"), "失败后没有保留旧成品");
        fail = false;
        await(service.bake());
        expectContent("D9-8");

        started = new CountDownLatch(1);
        proceed = new CountDownLatch(1);
        Files.writeString(source, "E");
        check(started.await(5, TimeUnit.SECONDS), "未开始耗时生成");
        Files.writeString(source, "F");
        started = null;
        proceed.countDown();
        expectContent("F9-10");
        stable(10);
        useAlternate = true;
        await(service.bake());
        expectContent("F2-11");
        Files.writeString(dependency, "old");
        stable(11);
        Files.writeString(nextDependency, "3");
        expectContent("F3-12");
    }

    static final class Chain extends Base implements BakeFunction {
        final Path input = FMLPaths.CONFIGDIR.get().resolve("chain-source.txt");
        final Path first = output.resolveSibling("first.txt"), last = output.resolveSibling("last.txt");
        final CountDownLatch generating = new CountDownLatch(1), release = new CountDownLatch(1);
        final AtomicInteger count = new AtomicInteger();
        volatile boolean circular, disabled;

        @Override public void bake(BakePort port) {
            if (disabled) return;
            changes.watchBake(port, circular ? last : input, first, p -> {
                generating.countDown();
                try {
                    check(release.await(5, TimeUnit.SECONDS), "生成等待超时");
                } catch (InterruptedException error) {
                    throw new AssertionError(error);
                }
                copy(input, first);
            });
            changes.watchBake(port, first, last, p -> copy(first, last));
        }

        private void copy(Path from, Path to) {
            try {
                Files.writeString(to, Files.readString(from) + "!");
                count.incrementAndGet();
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
    }

    private static void chain() throws Exception {
        var manager = ServerAccountManager.getInstance();
        manager.registerStorage("chain", Chain.class);
        var chain = (Chain) await(manager.get("chain"));
        Files.writeString(chain.input, "one");
        var queue = manager.getBake();
        var batch = new CountDownLatch(1);
        queue.submit(port -> {
            try { check(batch.await(5, TimeUnit.SECONDS), "未能排入两轮检查"); }
            catch (InterruptedException error) { throw new AssertionError(error); }
        });
        var first = queue.bake().toCompletableFuture();
        var second = queue.bake().toCompletableFuture();
        batch.countDown();
        try {
            check(chain.generating.await(5, TimeUnit.SECONDS) && !first.isDone() && !second.isDone(),
                    "合并检查时提前宣告完成");
        } finally {
            chain.release.countDown();
        }
        await(first);
        await(second);
        until(() -> chain.count.get() == 2, "两级成品未各生成一次");
        check(Files.readString(chain.last).equals("one!!"), "下游成品内容错误");
        chain.circular = true;
        try {
            await(queue.bake());
            throw new AssertionError("未拒绝互相依赖的烘焙声明");
        } catch (java.util.concurrent.ExecutionException expected) {
            check(expected.getCause() instanceof IllegalArgumentException, "未报告依赖环 " + expected);
        }
        chain.circular = false;
        Files.writeString(chain.input, "two");
        until(() -> chain.count.get() == 4, "文件变化未沿有效依赖链传播");
        check(Files.readString(chain.last).equals("two!!"), "下游成品没有使用最新数据");
        chain.disabled = true;
        await(queue.bake());
        Files.writeString(chain.input, "three");
        Thread.sleep(450);
        check(chain.count.get() == 4, "已撤销的声明继续烘焙");
    }

    private static void sharedProduct(DataTable table) throws Exception {
        var client = ClientManager.getInstance().getBake();
        int previous = writes.get();
        await(client.bake());
        stable(previous);
        var second = reader(ClientManager.getInstance().getSystemAccount(), "model");
        var first = reader(table, "model");
        clean(first, second);
        Files.writeString(source, "G");
        until(() -> text().equals("G3-" + (previous + 1)), "shared product writes expected " + (previous + 1));
        until(() -> dirty(first), "missing server notification");
        until(() -> dirty(second), "missing client notification");
        stable(previous + 1);
        ServerBackend.Lifecycle.stop();
        ServerAccountManager.Lifecycle.stop();
        Files.writeString(source, "H");
        until(() -> text().equals("H3-" + (previous + 2)), "服务端关闭影响了客户端独立监听");
        stable(previous + 2);
        ClientBackend.Lifecycle.stop();
        ClientManager.Lifecycle.stop();
        Files.writeString(source, "I");
        stable(previous + 2);
    }

    private static void clean(PermissionBridge... bridges) throws Exception {
        for (var bridge : bridges) check(number(await(bridge.call(null))) == 1 && !dirty(bridge), "读取后未置净");
    }
    private static boolean dirty(PermissionBridge bridge) { return bridge.getDirtyMark().getAsBoolean(); }

    private static String text() {
        try { return Files.readString(output); }
        catch (IOException pending) { return ""; }
    }
    private static void expectContent(String expected) throws Exception {
        until(() -> text().equals(expected), "成品内容错误，预期 " + expected);
    }
    private static void stable(int expected) throws Exception {
        Thread.sleep(420);
        check(writes.get() == expected, "写入数异常，预期 " + expected + " 实际 " + writes + " 内容 " + text());
    }
    private static void until(BooleanSupplier condition, String error) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(7);
        while (!condition.getAsBoolean()) {
            check(System.nanoTime() < end, error + "，写入数 " + writes + " 内容 " + text());
            Thread.sleep(10);
        }
    }
}
