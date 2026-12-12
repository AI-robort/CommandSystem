package org.blackhuhu.commandsystem.subsystem.database.command_system;

import com.google.common.hash.Hashing;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType.Definition;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType.Loaded;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackData;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackRegistry.MethodInfo;
import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.database.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.database.cache.ResourceCacheImpl;
import org.blackhuhu.commandsystem.subsystem.database.cache.ResourceCacheRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.cache.ResourceCacheRuntime;
import org.blackhuhu.commandsystem.subsystem.database.control_pack.ControlPackDataImpl;
import org.blackhuhu.commandsystem.subsystem.database.control_pack.ControlPackRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.control_pack.ControlPackRuntime;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebRuntime;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.blackhuhu.commandsystem.util.Side.SERVER;

/** 使用实际文件网、账号、缓存工作线程和控制包。通过可暂停的文件工厂确定复核时序。 */
public final class CommandSystemReadsCheck {
    private static final DataObjectCodec CODEC = DataObjectTypeRegister.builtins().create();
    private static final DataObject EMPTY = CODEC.builder().build();
    private static final Definition LOCAL = new Definition("test.local", 1);
    private static final Definition UPLOAD = new Definition("test.upload", 1);
    private static final ResourceCache.Key MAIN = new ResourceCache.Key(LOCAL.type(), "main");
    private static final String FILE = "theme.data";
    private static final String SOURCE = "baked.txt";
    private static final UUID PLAYER = UUID.randomUUID(), ACCOUNT = UUID.randomUUID();

    private static final class FileFactory implements WebNodeFactory<DataObject> {
        final CountDownLatch started = new CountDownLatch(1), resume = new CountDownLatch(1);
        final Thread main = Thread.currentThread();

        @Override public Class<DataObject> type() { return DataObject.class; }
        @Override public DataObject parse(String path, byte[] bytes) throws IOException {
            String text = new String(bytes, UTF_8);
            if (text.equals("pause")) {
                check(Thread.currentThread() != main, "文件读取阻塞了发起方");
                started.countDown();
                try {
                    check(resume.await(10, TimeUnit.SECONDS), "未恢复后台读取");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException(interrupted);
                }
            }
            return EMPTY.with("name", text);
        }
    }

    private static final class Session implements AutoCloseable {
        final ServerDatabaseRegistryImpl server = new ServerDatabaseRegistryImpl();
        final FileFactory factory = new FileFactory();
        final AtomicBoolean valid = new AtomicBoolean(true);
        final ResourceCacheRuntime cache;
        final CommandSystemReads reads;
        final DatabaseRegistry db;
        final FileWeb files;
        final ResourceCache store;
        final Path root;

        Session(Path root) {
            this.root = root;
            var caches = new ResourceCacheRegistryImpl(SERVER, root, CODEC);
            caches.senderPort(SERVER, "test", "1", true).registerSender(Pattern.compile(Pattern.quote(SOURCE)),
                    new ResourceCacheType() {
                        @Override public Definition definition() { return LOCAL; }
                        @Override public Entry submit(String path, SourceFiles files) {
                            return new Entry(MAIN.id(), path, Set.of(), Set.of());
                        }
                        @Override public void bake(Entry entry, Inputs inputs, OutputStream out) throws IOException {
                            try (var in = inputs.openFile(entry.entryFile())) { in.transferTo(out); }
                        }
                    });
            caches.receiverPort(SERVER, "test", "1").registerReceiver(LOCAL, String.class, (key, in) -> {
                String text = new String(in.readAllBytes(), UTF_8);
                return new Loaded<>(text, text.isEmpty() ? EMPTY : EMPTY.with("name", text));
            });
            caches.receiverPort(Side.CLIENT, "test", "1").registerReceiver(UPLOAD, String.class,
                    (key, in) -> new Loaded<>("private", EMPTY.with("source", key.id())));
            cache = new ResourceCacheRuntime(root, caches, CODEC);
            cache.start();
            var methods = new ControlPackRegistryImpl(SERVER);
            methods.registerMethod(new MethodInfo("manifest", "1", "test"), () -> (in, objects) ->
                    EMPTY.with("name", in.readText("pack.json")));
            methods.freeze();
            var packs = new ControlPackRuntime(root, () -> null, methods, CODEC);
            var registry = new CommandSystemDataRegistryImpl();
            registry.register("ui", port -> {
                port.registerFile("theme", FILE);
                port.registerCache("theme", MAIN);
                port.registerFile("file", FILE);
                port.registerCacheType("icons", LOCAL.type());
                port.registerCache("upload", new ResourceCache.Key(UPLOAD.type(), "avatar"));
                port.registerCacheType("uploads", UPLOAD.type());
            });
            registry.freeze(methods, caches, suffix -> factory);
            reads = new CommandSystemReads(registry, packs);
            server.attachControlPacks(packs);
            server.attachFileWeb(new FileWebRuntime(root, () -> null, suffix -> factory));
            server.attachResourceCache(cache);
            server.registerDatabaseMethod(FileWeb.KEY, new ModuleHandle<>(FileWebImpl.class));
            server.registerDatabaseMethod(ResourceCache.KEY, new ModuleHandle<>(ResourceCacheImpl.class));
            server.registerDatabaseMethod(ControlPackData.KEY, new ModuleHandle<>(ControlPackDataImpl.class));
            server.registerAsyncDataGetter(ControlPackData.READ, ControlPackData.KEY, ControlPackDataImpl::read);
            server.init(EMPTY);
            server.putAccount(ACCOUNT, EMPTY.with("playerId", PLAYER).with("accountId", ACCOUNT));
            db = server.forPlayer(PLAYER);
            files = db.get(FileWeb.KEY, FileWeb.class).orElseThrow();
            store = db.get(ResourceCache.KEY, ResourceCache.class).orElseThrow();
        }

        CompletionStage<DataObject> read(DataObject args, DirtyMarkTransfer dirty) {
            return reads.read(db, PLAYER, valid::get, args, dirty);
        }

        void publish(String text) throws Exception {
            var path = root.resolve(SOURCE);
            if (text == null) Files.delete(path);
            else Files.writeString(path, text);
            cache.refresh();
            await(() -> {
                cache.tick();
                var item = store.current(MAIN, String.class, null);
                return text == null ? item.isEmpty() : item.isPresent() && item.get().value().equals(text);
            });
        }

        @Override public void close() {
            factory.resume.countDown();
            reads.close();
            server.close();
        }
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("commandsystem-reads-").toRealPath();
        try (var s = new Session(root)) {
            packs(s);
            external(s);
            upload(s);
            duringRead(s);
            System.out.println("CommandSystemReadsCheck passed");
        } finally {
            try (var paths = Files.walk(root)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static void packs(Session s) throws Exception {
        var args = EMPTY.with("key", "manifest");
        reject(IllegalStateException.class, s.read(args, null));
        reject(IllegalArgumentException.class, s.read(args.with("path", "custom/a"), null));
        Files.writeString(Files.createDirectories(s.root.resolve("custom/a")).resolve("pack.json"), "A");
        s.server.putAccount(ACCOUNT, s.server.account(ACCOUNT).orElseThrow().with("controlPackKey", "custom.a"));
        var mark = new DirtyMarkTransfer();
        check(result(s.read(args, mark)) == result(s.db.read(ControlPackData.READ, args)), "没有复用选包结果");
        s.server.putAccount(ACCOUNT, s.server.account(ACCOUNT).orElseThrow().without("controlPackKey"));
        check(mark.markClean(), "取消选包后没有通知原调用方");
        reject(IllegalStateException.class, s.read(args, mark));
    }

    private static void external(Session s) throws Exception {
        var args = EMPTY.with("key", "theme");
        var icons = EMPTY.with("key", "icons");
        reject(IllegalArgumentException.class, s.read(EMPTY.with("key", FILE), null));
        reject(IllegalArgumentException.class, s.read(icons, null));
        reject(IllegalArgumentException.class, s.read(args.with("id", "main"), null));
        var failed = new DirtyMarkTransfer();
        reject(IOException.class, s.read(args, failed));
        var path = Files.writeString(s.root.resolve(FILE), "one");
        check(result(s.read(EMPTY.with("key", "file"), null)).getString("name").equals("one")
                && s.files.getNode(FILE).isEmpty(), "一次性文件读取泄漏根持有");
        var mark = new DirtyMarkTransfer();
        result(s.read(args, mark));
        result(s.read(args, mark));
        var node = s.files.getNode(FILE).orElseThrow();
        Files.writeString(path, "two");
        node.retryReload();
        check(mark.markClean() && result(s.read(args, null)).getString("name").equals("two"), "文件未通知");
        s.publish("");
        check(!failed.isDirty() && mark.markClean(), "首次缓存发布只通知成功监听");
        Files.writeString(path, "three");
        node.retryReload();
        check(!mark.isDirty(), "文件已被遮蔽，不应置脏");
        s.reads.tick();
        check(s.files.getNode(FILE).isEmpty() && result(s.read(args, mark)).values().isEmpty(), "空快照也应命中");
        s.publish("cached");
        check(mark.markClean() && result(s.read(icons.with("id", "main"), null)).getString("name").equals("cached"),
                "首次发布后的缓存更新未交付");
        s.publish(null);
        check(mark.markClean() && result(s.read(args, null)).getString("name").equals("three"), "缓存撤回应回到文件");
    }

    private static void upload(Session s) throws Exception {
        var queue = new ArrayDeque<DataObject>();
        try (var peer = s.cache.connect(PLAYER, queue::add)) {
            byte[] bytes = "content".getBytes(UTF_8);
            var offer = EMPTY.with("op", "cache.offer").with("serial", 1L).with("type", UPLOAD.type())
                    .with("version", UPLOAD.formatVersion()).with("id", "avatar").with("size", (long) bytes.length)
                    .with("hash", Hashing.sha256().hashBytes(bytes).toString());
            peer.receive(offer);
            await(() -> {
                peer.tick();
                return queue.stream().anyMatch(item -> item.getString("op").equals("cache.request"));
            });
            peer.receive(offer.with("op", "cache.content").with("bytes", bytes));
            String expected = PLAYER + "/avatar";
            await(() -> {
                peer.tick();
                return s.store.current(new ResourceCache.Key(UPLOAD.type(), expected), String.class, null).isPresent();
            });
            for (var args : new DataObject[]{EMPTY.with("key", "upload"), EMPTY.with("key", "uploads").with("id", "avatar")}) {
                check(result(s.read(args, null)).getString("source").equals(expected), "未绑定真实上传者");
                reject(SecurityException.class, s.reads.read(s.db, null, s.valid::get, args, null));
            }
            reject(IllegalStateException.class, s.read(EMPTY.with("key", "uploads").with("id", expected), null));
        }
        reject(IllegalStateException.class, s.read(EMPTY.with("key", "upload"), null));
    }

    private static void duringRead(Session s) throws Exception {
        Files.writeString(s.root.resolve(FILE), "pause");
        var mark = new DirtyMarkTransfer();
        var args = EMPTY.with("key", "theme");
        var future = s.read(args, mark);
        try {
            check(s.factory.started.await(10, TimeUnit.SECONDS), "未进入文件工厂");
            s.publish("latest");
        } finally {
            s.factory.resume.countDown();
        }
        check(result(future).getString("name").equals("latest") && s.files.getNode(FILE).isEmpty()
                && !mark.isDirty(), "加载期间新发布的缓存没有接管");
        result(s.read(EMPTY.with("key", "file"), mark));
        s.valid.set(false);
        s.reads.tick();
        check(!mark.isDirty() && s.files.getNode(FILE).isEmpty(), "失效监听仍持有文件根");
        reject(SecurityException.class, s.read(args, mark));
        s.reads.close();
        reject(IllegalStateException.class, s.read(args, mark));
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            check(System.nanoTime() < end, "等待后台发布超时");
            Thread.sleep(5);
        }
    }

    private static DataObject result(CompletionStage<DataObject> stage) throws Exception {
        return stage.toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    private static void reject(Class<? extends Exception> type, CompletionStage<DataObject> stage) throws Exception {
        try {
            result(stage);
            throw new AssertionError("应拒绝 " + type);
        } catch (ExecutionException failure) {
            if (!type.isInstance(failure.getCause())) throw failure;
        }
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
