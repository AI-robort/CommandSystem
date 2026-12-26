package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLPaths;
import org.blackhuhu.commandsystem.api.backend.CommandFrame;
import org.blackhuhu.commandsystem.api.database.cache.BakeFunction;
import org.blackhuhu.commandsystem.api.database.cache.BakePort;
import org.blackhuhu.commandsystem.api.database.cache.BakeService;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterBackend;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterCommand;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.backend.ClientBackend;
import org.blackhuhu.commandsystem.backend.ServerBackend;
import org.blackhuhu.commandsystem.subsystem.bake.BakeBackendImpl;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.file.build;
import org.blackhuhu.commandsystem.event.TestFileServices;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.blackhuhu.commandsystem.api.BackendCommandCheck.*;

/** 经正式指令树和管理器提交，文件均位于独立配置目录。 */
public final class BakeCommandCheck {
    private static final String COMMAND = "bake {\"request\":\"server/preview.txt\"}";
    private static final String BATCH = "bake {\"request\":[\"labels#bake\",\"icons\",\"labels#bake\"]}";
    private static final AtomicInteger constructed = new AtomicInteger(), writes = new AtomicInteger();
    private static final AtomicInteger labels = new AtomicInteger(), icons = new AtomicInteger();
    private static Path source, product;
    private static volatile boolean invalid;

    @Version("1") @RegisterDatabase("preview")
    public static final class Preview implements DataStorage, BakeFunction {
        public Preview() { constructed.incrementAndGet(); }
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public List<Path> getSources() { return List.of(source); }
        @Override public Optional<Path> getTarget() { return Optional.of(product); }
        @Override public boolean isValid() { return !invalid; }
        @Override public void bake(BakePort port) {
            check(Side.current() == Side.SERVER, "静态文件串端");
            invalid = false;
            try { Files.writeString(product, Files.readString(source) + writes.incrementAndGet()); }
            catch (IOException e) { throw new UncheckedIOException(e); }
        }
    }

    @Version("1") @RegisterDatabase("labels")
    public static final class Labels implements DataStorage, BakeFunction {
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public void bake(BakePort port) { port.submit(ignored -> labels.incrementAndGet()); }
    }

    @Version("1") @RegisterDatabase("icons")
    public static final class Icons implements DataStorage, BakeFunction {
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public void bake(BakePort port) { port.submit(ignored -> icons.incrementAndGet()); }
    }

    @Version("1") @RegisterBackend(key = "bake-test", side = Side.SERVER)
    public static final class Relay extends BackendCommandCheck.Module {
        @RegisterCommand(template = "relay", side = Side.SERVER)
        public CompletionStage<DataObject> relay(CommandFrame frame, DataObject input) { return frame.call(COMMAND); }

        @RegisterCommand(template = "calculate", side = Side.SERVER)
        public CompletionStage<DataObject> calculate(DataObject input) {
            return ServerAccountManager.getInstance().getBake().submitAsync(p -> object("answer", 42L));
        }
    }

    public static void main(String[] args) throws Exception {
        FMLPaths.loadAbsolutePaths(Files.createTempDirectory("commandsystem-bake-commands-"));
        var config = FMLPaths.CONFIGDIR.get();
        source = Files.writeString(Files.createDirectories(build.ROOT.resolve(config)).resolve("preview.txt"), "A");
        product = build.BAKE.resolve(config).resolve("server/preview.txt");
        var rules = RegistryScan.rules();
        RegistryScan.scan(VersionRegistrationCheck.read(BakeBackendImpl.class, Preview.class, Relay.class, Labels.class, Icons.class),
                Dist.CLIENT, "bake-command", rules);
        RegistryScan.registerMembers(rules, Dist.CLIENT);
        var services = new TestFileServices();
        try (services) {
            ClientManager.Lifecycle.start();
            ServerAccountManager.Lifecycle.start();
            var clientHost = ClientBackend.Lifecycle.start(Runnable::run, System::nanoTime);
            var serverHost = ServerBackend.Lifecycle.start(Runnable::run, System::nanoTime);
            try {
                var id = UUID.randomUUID();
                CallIdentity.PlayerIdentity player = () -> id;
                serverHost.connect(id, () -> true, ignored -> {});
                clientHost.connect(id, () -> true, ignored -> {});
                expect(client().function(player, COMMAND), "FORBIDDEN");
                expect(server().function(player, COMMAND), "FORBIDDEN");
                expect(server().function(player, BATCH), "FORBIDDEN");
                expect(client().function(player, "bake"), "FORBIDDEN");
                expect(server().function(player, "bake"), "FORBIDDEN");
                expect(server().function(player, "relay"), "FORBIDDEN");
                check(constructed.get() == 0 && !Files.exists(product), "未授权指令触发了检查");
                expect(server().function(SYSTEM, "bake {\"request\":\"../x\"}"), "INVALID_ARGUMENT");
                expect(server().function(SYSTEM, "bake {\"request\":\"*\"}"), "INVALID_ARGUMENT");
                expect(server().function(SYSTEM, "bake {\"request\":\"preview\",\"target\":\"x\"}"), "INVALID_ARGUMENT");
                for (String invalid : List.of("[]", "[\"preview\",null]", "[\"preview\",1]", "[\"preview\",{}]",
                        "[\"preview\",[\"preview\"]]", "[\"preview\",\" \"]", "[\"preview\",\"../x\"]", "[\"preview\",\"*\"]"))
                    expect(server().function(SYSTEM, "bake {\"request\":" + invalid + "}"), "INVALID_ARGUMENT");
                expect(server().function(SYSTEM, "bake {\"request\":[\"preview\"],\"ticket\":\"" + id + "\"}"), "INVALID_ARGUMENT");
                check(constructed.get() == 0, "批量指令校验失败却执行了前面的入口");
                check(call(BATCH).values().isEmpty() && labels.get() == 1 && icons.get() == 1 && writes.get() == 0,
                        "指定入口漏执行、重复执行、提前返回或扩大为全盘扫描");
                expect(server().function(SYSTEM, "bake {\"request\":[\"unregistered.txt\",\"labels#bake\"]}"), "UNKNOWN_BAKE");
                check(labels.get() == 2 && icons.get() == 1 && writes.get() == 0, "未命中阻断了其余入口");
                check(call(COMMAND).get("errorCode").isEmpty() && writes.get() == 1, "文件引用未命中登记的生成函数");
                check(call("bake").values().isEmpty() && writes.get() == 1, "无参扫描没有复用有效成品");
                check(call("bake {\"request\":[\"preview\",\"labels\",\"labels#bake\",\"icons\",\"preview.txt\",\"server/preview.txt\"]}")
                        .values().isEmpty() && labels.get() == 4 && icons.get() == 3 && writes.get() == 1,
                        "同一轮中同一方法被存储名、方法名和文件路径重复触发");
                check(call("bake {\"request\":\"preview.txt\"}").get("errorCode").isEmpty() && writes.get() == 1,
                        "无法按原文件定位或重复写入");
                expect(server().function(SYSTEM, "bake {\"request\":\"unregistered.txt\"}"), "UNKNOWN_BAKE");
                check(call("relay").get("errorCode").isEmpty() && writes.get() == 1, "成品未复用");
                invalid = true;
                check(call("bake {\"request\":\"preview#bake\"}").get("errorCode").isEmpty() && writes.get() == 2,
                        "懒加载丢失附加校验");
                Files.writeString(source, "B");
                until(() -> writes.get() == 3 && "B3".equals(content()));
                Files.writeString(product, "damaged");
                until(() -> writes.get() == 4 && "B4".equals(content()));
                check(number(call("calculate"), "answer") == 42, "系统子指令内的动态提交失败");
                var service = ServerAccountManager.getInstance().getBake();
                dynamic(service);
                check(writes.get() == 4, "动态提交触发了无关的静态烘焙");
                ServerBackend.Lifecycle.stop();
                failure(service.submitAsync(p -> object("v", 1L)), RejectedExecutionException.class);
            } finally {
                ClientBackend.Lifecycle.stop();
                ServerBackend.Lifecycle.stop();
                ServerAccountManager.Lifecycle.stop();
                ClientManager.Lifecycle.stop();
            }
        }
        System.out.println("BakeCommandCheck passed: system routing, file metadata, validity, watching, async reuse, failure and close");
    }

    private static void dynamic(BakeService service) throws Exception {
        for (String name : List.of("client/wrong.txt", "server/extra/wrong.txt", "remote/wrong.txt", "client", "server")) {
            failure(service.submitAsync(object("request", name), ignored -> {
                throw new AssertionError("不允许在该目录生成 " + name);
            }), IllegalArgumentException.class);
        }
        var file = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("request", "server/data", "version", "1"));
        var calls = new AtomicInteger();
        var started = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        var first = service.submitAsync(file, port -> {
            check(port == service && Side.current() == Side.SERVER, "异步任务端口或线程错误");
            started.countDown();
            try { check(finish.await(5, TimeUnit.SECONDS), "动态任务超时"); }
            catch (InterruptedException e) { throw new AssertionError(e); }
            return object("value", (long) calls.incrementAndGet());
        });
        check(started.await(5, TimeUnit.SECONDS), "未启动生成");
        var other = service.submitAsync(file, port -> { throw new AssertionError("重复执行"); });
        var cancelled = service.submitAsync(file, port -> { throw new AssertionError("重复执行"); });
        cancelled.toCompletableFuture().cancel(false);
        finish.countDown();
        var result = await(first);
        result.put("value", 99L);
        check(number(await(other), "value") == 1, "等待者共用可变结果");
        check(number(await(service.submitAsync(file, p -> object("value", 88L))), "value") == 1, "同版未复用");
        file.put("version", "2");
        check(number(await(service.submitAsync(file, p -> object("value", (long) calls.incrementAndGet()))), "value") == 2,
                "不同版本复用了原结果");
        failure(service.submitAsync(p -> { throw new IllegalArgumentException("expected failure"); }), IllegalArgumentException.class);
        failure(service.submitAsync(p -> null), NullPointerException.class);
        var out = product.resolveSibling("other.txt");
        var description = object("request", "server/other.txt");
        service.submit(description, port -> {
            try { Files.writeString(out, "done"); }
            catch (IOException error) { throw new UncheckedIOException(error); }
        });
        await(service.submitAsync(port -> object("done", true)));
        check("done".equals(Files.readString(out)), "普通带文件提交未按序执行");
    }

    private static void failure(CompletionStage<DataObject> stage, Class<? extends Throwable> type) throws Exception {
        try { await(stage); throw new AssertionError("未报告异常 " + type); }
        catch (ExecutionException expected) { check(type.isInstance(expected.getCause()), "错误的异常 " + expected); }
    }

    private static String content() {
        try { return Files.readString(product); }
        catch (IOException error) { return ""; }
    }

    private static void until(BooleanSupplier condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        while (!condition.getAsBoolean()) {
            check(System.nanoTime() < end, "文件变化没有正确触发烘焙 " + content());
            Thread.sleep(10);
        }
    }
}
