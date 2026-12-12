package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.database.cache.RegisterResourceCaches;
import org.blackhuhu.commandsystem.api.database.cache.RegisterResourceCaches.From;
import org.blackhuhu.commandsystem.api.database.cache.RegisterResourceCaches.To;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheRegistry.Receiver;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheRegistry.Sender;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheRegistry.StoreInfo;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType.Definition;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.ResourceCacheMethodRegister;
import org.blackhuhu.commandsystem.subsystem.database.cache.ResourceCacheRegistryImpl;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.blackhuhu.commandsystem.util.Side.CLIENT;
import static org.blackhuhu.commandsystem.util.Side.COMMON;
import static org.blackhuhu.commandsystem.util.Side.SERVER;

/** 真实 FML 扫描，不启动文件任务。四种方向可复用组键，注册时不能创建缓存目录。 */
public final class ResourceCacheRegistrationCheck {
    private static final Path ROOT = Path.of("build", "tmp", "cache-registration-" + UUID.randomUUID());
    private static final Pattern PATHS = Pattern.compile("models/.+\\.json");
    private static final Definition MODEL = new Definition("model", 2);
    private static final Definition LEGACY = new Definition("model", 1);
    private static final Definition ICON = new Definition("icon", 1);
    private static final Definition UPLOAD = new Definition("upload", 1);
    private static final Definition LOCAL = new Definition("local", 1);
    private static int fromServer, toClient, clientLocal;

    private record Task(Definition definition) implements ResourceCacheType {
        @Override public Entry submit(String path, SourceFiles sources) { throw new AssertionError(); }
        @Override public void bake(Entry entry, Inputs inputs, OutputStream output) { throw new AssertionError(); }
    }

    private static void receive(Receiver port, Definition definition) {
        port.registerReceiver(definition, String.class, (key, input) -> { throw new AssertionError(); });
    }

    @Version("1.9") @RegisterResourceCaches(key = "group")
    private static final class Old {
        @From(SERVER) public static void send(Sender port) { throw new AssertionError("执行落选类"); }
        @To(CLIENT) public static void read(Receiver port) { throw new AssertionError("执行落选类"); }
    }

    @Version("1.10") @RegisterResourceCaches(key = "group")
    private static final class Download {
        @From(value = SERVER, watchChanges = false)
        public static void send(Sender port) {
            fromServer++;
            port.registerSender(PATHS, new Task(MODEL));
            port.registerSender(PATHS, new Task(ICON));
        }
        @To(CLIENT)
        public static void read(Receiver port) {
            toClient++;
            receive(port, MODEL);
            receive(port, LEGACY);
            receive(port, ICON);
        }
    }

    @Version("1") @RegisterResourceCaches(key = "group")
    private static final class LocalServer {
        @From(SERVER) public static void send(Sender port) { port.registerSender(PATHS, new Task(MODEL)); }
        @To(SERVER) public static void read(Receiver port) { receive(port, MODEL); }
    }

    @Version("1") @RegisterResourceCaches(key = "group")
    private static final class LocalClient {
        @From(CLIENT) public static void send(Sender port) { clientLocal++; port.registerSender(PATHS, new Task(LOCAL)); }
        @To(CLIENT) public static void read(Receiver port) { receive(port, LOCAL); }
    }

    @Version("1") @RegisterResourceCaches(key = "group")
    private static final class Upload {
        @From(CLIENT) public static void send(Sender port) { port.registerSender(PATHS, new Task(UPLOAD)); }
        @To(SERVER) public static void read(Receiver port) { receive(port, UPLOAD); }
    }

    @Version("1") @RegisterResourceCaches(key = "bad")
    private static final class Missing {
        @From(SERVER) public static void send(Sender port) {}
    }

    @Version("1") @RegisterResourceCaches(key = "bad")
    private static final class InvalidSide {
        @From(COMMON) public static void send(Sender port) {}
        @To(CLIENT) public static void read(Receiver port) {}
    }

    @Version("1") @RegisterResourceCaches(key = "bad")
    private static final class InvalidSignature {
        @From(CLIENT) public static void send(Receiver wrong) {}
        @To(CLIENT) public static void read(Receiver port) {}
    }

    public static void main(String[] args) throws Exception {
        var bridge = new ResourceCacheMethodRegister();
        var codec = DataObjectTypeRegister.builtins().create();
        scan(bridge, Dist.CLIENT, "base", Old.class, LocalClient.class, LocalServer.class, Upload.class);
        scan(bridge, Dist.CLIENT, "addon", Download.class);
        check(fromServer == 0 && toClient == 0 && clientLocal == 0, "扫描期间调用了注册函数");
        try (var server = bridge.create(SERVER, ROOT, codec)) {
            check(fromServer == 1 && toClient == 0 && clientLocal == 0, "服务端执行客户端入口");
            var info = new StoreInfo(new Definition("private", 1), SERVER, CLIENT, "host", "3");
            var store = server.registerStore(info);
            expect(IllegalStateException.class, () -> store.lookup("a"));
            expect(IllegalArgumentException.class, () -> server.registerStore(info));
            expect(IllegalArgumentException.class, () -> server.registerStore(new StoreInfo(MODEL, SERVER, CLIENT, "other", "1")));
            expect(IllegalStateException.class, server::senders);
            server.freeze();
            server.freeze();
            check(server.senders().size() == 3 && server.receivers().size() == 2, "同组不同方向被覆盖");
            var remote = server.sender(CLIENT, "model");
            var local = server.sender(SERVER, "model");
            check(remote.info().equals(new StoreInfo(MODEL, SERVER, CLIENT, "addon", "1.10"))
                    && !remote.watchChanges() && local.watchChanges(), "选版、来源或监听范围错误");
            check(remote.paths().matcher("models/one.json").matches() && remote.task().definition().equals(MODEL),
                    "入口规则不匹配");
            check(local.store() == server.receiver(MODEL).store() && local.store() != remote.store(), "方向存储混淆");
            check(server.receiver(UPLOAD).from() == CLIENT && server.receiver(ICON) == null, "装配了非本端读取器");
            check(server.store(info) == store && server.receiver("private") == null && server.sender(CLIENT, "private") == null,
                    "私有存储泄露到公共表");
            expect(UnsupportedOperationException.class, () -> server.senders().clear());
            expect(UnsupportedOperationException.class, () -> server.receivers().clear());
            expect(IllegalStateException.class, () -> server.registerStore(info));
        }
        try (var client = bridge.create(CLIENT, ROOT, codec)) {
            client.freeze();
            check(fromServer == 1 && toClient == 1 && clientLocal == 1, "客户端入口执行次数异常");
            check(client.receiver(LEGACY).type() == String.class && client.receiver(MODEL).from() == SERVER
                    && client.receiver(new Definition("model", 3)) == null, "完整格式匹配错误");
            check(client.sender(SERVER, UPLOAD.type()).from() == CLIENT && client.receiver(UPLOAD) == null, "上传方向异常");
        }
        var dedicated = new ResourceCacheMethodRegister();
        scan(dedicated, Dist.DEDICATED_SERVER, "base", LocalClient.class, InvalidSignature.class, LocalServer.class);
        try (var server = dedicated.create(SERVER, ROOT, codec)) {
            server.freeze();
            check(clientLocal == 1 && server.senders().size() == 1, "独立服装配了本地客户端声明");
        }
        expect(RuntimeException.class, () -> scan(bridge, Dist.CLIENT, "bad", Missing.class));
        expect(RuntimeException.class, () -> scan(bridge, Dist.CLIENT, "bad", InvalidSide.class));
        scan(bridge, Dist.CLIENT, "bad", InvalidSignature.class);
        expect(IllegalArgumentException.class, () -> bridge.create(CLIENT, ROOT, codec));
        contracts(new ResourceCacheRegistryImpl(SERVER, ROOT, codec));
        check(!Files.exists(ROOT), "登记期间访问了缓存目录");
        System.out.println("ResourceCacheRegistrationCheck passed");
    }

    private static void contracts(ResourceCacheRegistryImpl registry) throws Exception {
        var sender = registry.senderPort(SERVER, "host", "1", true);
        var receiver = registry.receiverPort(SERVER, "host", "1");
        sender.registerSender(PATHS, new Task(MODEL));
        expect(IllegalStateException.class, registry::freeze);
        expect(IllegalArgumentException.class, () -> sender.registerSender(PATHS, new Task(LEGACY)));
        expect(IllegalArgumentException.class, () -> sender.registerSender(PATHS, new Task(new Definition("invalid", 0))));
        expect(IllegalArgumentException.class, () -> registry.registerStore(new StoreInfo(LOCAL, CLIENT, CLIENT, "local", "1")));
        expect(IllegalArgumentException.class, () -> registry.registerStore(new StoreInfo(LOCAL, COMMON, SERVER, "base", "1")));
        receive(receiver, MODEL);
        expect(IllegalArgumentException.class, () -> receive(receiver, MODEL));
        expect(IllegalArgumentException.class, () -> receive(registry.receiverPort(CLIENT, "host", "1"), LEGACY));
        expect(IllegalArgumentException.class, () -> receiver.registerReceiver(LEGACY, Integer.class, (k, in) -> null));
        registry.freeze();
        expect(IllegalStateException.class, () -> sender.registerSender(PATHS, new Task(ICON)));
        expect(IllegalStateException.class, () -> receive(receiver, ICON));
        var store = registry.receiver(MODEL).store();
        registry.close();
        registry.close();
        check(!registry.active(), "关闭后仍有效");
        expect(IllegalStateException.class, registry::freeze);
        expect(IllegalStateException.class, registry::receivers);
        expect(IllegalStateException.class, () -> store.lookup("x"));
    }

    private static void scan(ResourceCacheMethodRegister bridge, Dist dist, String modId, Class<?>... classes) throws Exception {
        AutoRegistry.scan(VersionRegistrationCheck.read(classes), dist, modId,
                Map.of(RegisterResourceCaches.class.getName(), bridge));
    }

    @FunctionalInterface private interface Action { void run() throws Exception; }

    private static void expect(Class<? extends RuntimeException> type, Action action) throws Exception {
        try {
            action.run();
        } catch (RuntimeException failure) {
            if (type.isInstance(failure)) return;
            throw failure;
        }
        throw new AssertionError("缺少预期异常 " + type.getSimpleName());
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }
}
