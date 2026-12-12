package org.blackhuhu.commandsystem.subsystem.database.control_pack;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackBaker;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackData;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackRegistry.MethodInfo;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.client.ClientDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.server.DatabaseSession;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.blackhuhu.commandsystem.api.database.control_pack.ControlPackData.READ;
import static org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry.CONTROL_PACK_KEY;

/** 通过两端数据库入口，验证账号授权和共享烘焙结果具有独立的生命周期。 */
public final class ControlPackDataCheck {
    private static final DataObjectCodec OBJECTS = DataObjectTypeRegister.builtins().create();
    private static final DataObject EMPTY = OBJECTS.builder().build();
    private static final DataObject ARGS = EMPTY.with("key", "summary");

    private static ControlPackRuntime install(DatabaseRegistryImpl db, Side side, Path root, ControlPackBaker baker) {
        var registry = new ControlPackRegistryImpl(side);
        registry.registerMethod(new MethodInfo("summary", "1.0.0", "test"), () -> baker);
        registry.freeze();
        var runtime = new ControlPackRuntime(root, () -> null, registry, OBJECTS);
        db.attachControlPacks(runtime);
        db.registerDatabaseMethod(ControlPackData.KEY, new ModuleHandle<>(ControlPackDataImpl.class));
        db.registerAsyncDataGetter(READ, ControlPackData.KEY, ControlPackDataImpl::read);
        db.init(EMPTY);
        return runtime;
    }

    private static Path create(Path root, String name, String content) throws IOException {
        Path dir = Files.createDirectories(root.resolve("custom").resolve(name));
        Files.writeString(dir.resolve("pack.json"), "{}");
        return Files.writeString(dir.resolve("summary.txt"), content);
    }

    private static DataObject account(UUID player, UUID account) {
        return EMPTY.with("playerId", player).with("accountId", account).with(CONTROL_PACK_KEY, "custom.alpha");
    }

    private static DataObject result(CompletionStage<DataObject> stage) throws Exception {
        return stage.toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    private static void reject(Class<? extends Throwable> type, CompletionStage<DataObject> stage) throws Exception {
        try {
            result(stage);
            throw new AssertionError("应拒绝读取 " + type.getSimpleName());
        } catch (ExecutionException failure) {
            if (!type.isInstance(failure.getCause())) throw failure;
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void run(Path root) throws Exception {
        Path local = root.resolve("client");
        Path alpha = create(root, "alpha", "A");
        create(root, "beta", "B");
        create(local, "alpha", "local");
        UUID player = UUID.randomUUID(), other = UUID.randomUUID();
        UUID first = UUID.randomUUID(), second = UUID.randomUUID(), next = UUID.randomUUID();
        var starts = new AtomicInteger();
        var started = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        try (var server = new ServerDatabaseRegistryImpl();
             var client = new ClientDatabaseRegistryImpl(OBJECTS, packet -> {
                 throw new AssertionError("客户端内容键不能走 COMMON 请求桩");
             });
             var session = new DatabaseSession(server, player, OBJECTS,
                     packet -> client.receive(OBJECTS.decode(OBJECTS.encode(packet))))) {
            var runtime = install(server, Side.SERVER, root, (input, objects) -> {
                if (starts.incrementAndGet() == 1) {
                    started.countDown();
                    try {
                        if (!resume.await(10, TimeUnit.SECONDS)) throw new IOException("等待换包超时");
                    } catch (InterruptedException failure) {
                        Thread.currentThread().interrupt();
                        throw new IOException(failure);
                    }
                }
                return objects.builder().put("content", input.readText("summary.txt")).build();
            });
            install(client, Side.CLIENT, local, (input, objects) ->
                    objects.builder().put("content", input.readText("summary.txt")).build());
            var selected = account(player, first);
            var beta = selected.with(CONTROL_PACK_KEY, "custom.beta");
            server.putAccount(first, selected);
            server.putAccount(second, account(other, second));
            server.putAccount(next, account(player, next).without(CONTROL_PACK_KEY));
            session.tick();
            var a = server.forPlayer(player);
            var b = server.forPlayer(other);
            var moduleA = a.get(ControlPackData.KEY, ControlPackData.class).orElseThrow();
            var moduleB = b.get(ControlPackData.KEY, ControlPackData.class).orElseThrow();
            reject(IllegalArgumentException.class, moduleA.read(ARGS.with(CONTROL_PACK_KEY, "custom.beta"), null));
            reject(IllegalArgumentException.class, a.read(READ, ARGS.with("key", "unknown")));
            reject(SecurityException.class, server.read(READ, ARGS));

            var stale = new DirtyMarkTransfer();
            var valid = new DirtyMarkTransfer();
            var pending = a.read(READ, ARGS, stale);
            check(started.await(10, TimeUnit.SECONDS), "首个读取应进入烘焙");
            var shared = moduleB.read(ARGS, valid);
            check(moduleB.read(ARGS, null).toCompletableFuture().cancel(false), "允许单独取消一个读取");
            server.putAccount(first, beta);
            server.putAccount(first, selected);
            resume.countDown();
            reject(SecurityException.class, pending);
            var content = result(shared);
            var dirty = new DirtyMarkTransfer();
            check(content.getString("content").equals("A") && result(a.read(READ, ARGS, dirty)) == content
                    && starts.get() == 1, "不同账号共享一次烘焙，换回同名包不能复活旧请求");

            var both = new DirtyMarkTransfer();
            result(b.read(READ, ARGS, both));
            result(moduleA.read(ARGS, both));
            var localDirty = new DirtyMarkTransfer();
            check(result(client.read(READ, ARGS, localDirty)).getString("content").equals("local"),
                    "同名包在客户端读取本地内容");
            server.putAccount(first, beta);
            session.tick();
            check(dirty.markClean() && both.markClean() && localDirty.markClean() && !valid.isDirty()
                    && !stale.isDirty(), "只有原选包成功建立的监听收到换包通知");
            reject(IOException.class, client.read(READ, ARGS, localDirty));
            check(result(a.read(READ, ARGS, dirty)).getString("content").equals("B"), "新选择读取另一包");

            Files.writeString(alpha, "updated");
            runtime.refresh().get(10, TimeUnit.SECONDS);
            check(valid.markClean() && both.markClean() && !dirty.isDirty() && !stale.isDirty()
                    && result(b.read(READ, ARGS)).getString("content").equals("updated"),
                    "共享标记仍监听另一账号，换包者不再接收旧包的更新");
            server.bindAccount(player, next);
            session.tick();
            check(dirty.markClean() && !localDirty.isDirty(), "切号通知当前选择，读取失败不建立监听");
            reject(SecurityException.class, moduleA.read(ARGS, null));
            reject(IllegalStateException.class, server.forPlayer(player).read(READ, ARGS));
            reject(IllegalStateException.class, client.read(READ, ARGS));
            server.bindAccount(player, first);
            server.putAccount(first, selected);
            session.tick();
            reject(SecurityException.class, moduleA.read(ARGS, null));
            result(client.read(READ, ARGS, localDirty));
            client.disconnect();
            check(localDirty.markClean(), "断连撤销客户端成功的读取");
            reject(SecurityException.class, client.read(READ, ARGS));
        } finally {
            resume.countDown();
        }
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("control-pack-data-");
        try {
            run(root);
            System.out.println("ControlPackDataCheck passed");
        } finally {
            try (var paths = Files.walk(root)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
}
