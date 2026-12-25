package org.blackhuhu.commandsystem.api;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLPaths;
import org.blackhuhu.commandsystem.api.database.annotation.Bake;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataBridge;
import org.blackhuhu.commandsystem.api.database.cache.BakeFunction;
import org.blackhuhu.commandsystem.api.database.cache.BakePort;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.file.RegisterFileCodec;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.storage.StorageChanges;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.backend.ServerBackend;
import org.blackhuhu.commandsystem.backend.bake.BakeBackendImpl;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.file.build;
import org.blackhuhu.commandsystem.database.server.WorldAccounts;
import org.blackhuhu.commandsystem.event.TestFileServices;
import org.blackhuhu.commandsystem.subsystem.file_reader_write.JsonFileReader;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** 读取只走已签发的桥。外部文件改动和暂停生成用来模拟失效、并发等待与失败。 */
public final class BakedReadCheck {
    private static final String KEY = "test:views";
    private static final UUID A = UUID.randomUUID(), B = UUID.randomUUID();
    private static final CountDownLatch started = new CountDownLatch(1), resume = new CountDownLatch(1);
    private static final CountDownLatch scanning = new CountDownLatch(1), publish = new CountDownLatch(1);
    private static final String VIEW = "server/view.txt";
    private static final String READY = "server/ready.summary.TxT";
    private static final String NO_READER = "server/unknown.writeonly";
    private static final AtomicInteger constructed = new AtomicInteger();
    private static final String REPORT = "server/report.txt";
    private static final String VERSIONED = "server/versioned.JSON";
    private static Path source, product;

    @Version("1") @RegisterFileCodec("txt")
    public static final class OldReader implements DataFileReader.Reader {
        public OldReader() { throw new AssertionError("constructed losing codec"); }
        @Override public DataObject read(Path file) { throw new AssertionError(); }
    }

    @Version("2") @RegisterFileCodec("TXT")
    public static final class ProductReader implements DataFileReader.Reader {
        public ProductReader() { constructed.incrementAndGet(); }
        @Override public DataObject read(Path file) throws IOException {
            String text = Files.readString(file);
            if (!text.startsWith("done:")) throw new IOException("corrupt product");
            return data(Map.of("value", text));
        }
    }

    @Version("1") @RegisterFileCodec("writeonly")
    public static final class WriteOnly implements DataFileReader.Writer {
        public WriteOnly() { throw new AssertionError("read initialized a writer"); }
        @Override public void write(Path file, DataObject data) { throw new AssertionError(); }
    }

    @RegisterDatabase(value = KEY, side = Side.SERVER) @Version("1")
    public static final class Views implements DataStorage, BakeFunction {
        private StorageChanges changes;
        private volatile int writes;
        private int reports;
        @Override public boolean has(String key, Class<?> type, Class<?>... more) { return false; }
        @Override public void init(DataObject shared) {
            changes = shared.get(CHANGES).orElseThrow().toJava(StorageChanges.class);
        }

        @Override public List<Path> getSources() { return List.of(source); }
        @Bake(product = VIEW)
        @Override public void bake(BakePort port) {
            check(Side.current() == Side.SERVER, "wrong worker side");
            int version = ++writes;
            try {
                if (version == 1) {
                    started.countDown();
                    check(resume.await(8, TimeUnit.SECONDS), "test gate timed out");
                }
                String input = Files.readString(source);
                Files.writeString(product, "done:" + input);
                if (input.equals("fail")) throw new IllegalStateException("expected failed generation");
            } catch (IOException e) { throw new UncheckedIOException(e); }
            catch (InterruptedException e) { throw new IllegalStateException(e); }
        }

        @Bake(product = READY)
        private void buildSummary(BakePort port) {
            throw new AssertionError("prebuilt product was generated again");
        }

        @Bake(product = NO_READER)
        private void unreadable(BakePort port) {
            throw new AssertionError("missing reader triggered generation");
        }

        @RegisterDataBridge private CompletionStage<DataObject> missing(DataTable table, DataObject input) {
            return changes.readBaked("unreadable");
        }

        @Bake(product = REPORT)
        private void buildReport(BakePort port) throws IOException, InterruptedException {
            scanning.countDown();
            check(publish.await(8, TimeUnit.SECONDS), "startup did not release generator");
            Files.writeString(build.BAKE.resolve(FMLPaths.CONFIGDIR.get()).resolve(REPORT), "done:report-" + ++reports);
        }

        @RegisterDataBridge private CompletionStage<DataObject> report(DataTable table, DataObject input,
                                                                        DirtyMarkTransfer dirty) {
            return changes.readBaked("buildReport", dirty).thenApply(this::withWrites);
        }

        private DataObject withWrites(DataObject value) {
            if (value.get("errorCode").isEmpty()) value.put("writes", (long) writes);
            return value;
        }

        @RegisterDataBridge private CompletionStage<DataObject> raw(DataTable table, DataObject input) {
            return CompletableFuture.supplyAsync(() -> {
                try { return data(Map.of("value", Files.readString(source), "writes", (long) writes)); }
                catch (IOException e) { throw new UncheckedIOException(e); }
            });
        }

        @RegisterDataBridge private CompletionStage<DataObject> name(DataTable table, DataObject input) {
            return table.getDataNode(KEY).thenApply(node -> { node.put(input); return input; });
        }

        @RegisterDataBridge private CompletionStage<DataObject> baked(DataTable table, DataObject input,
                                                                       DirtyMarkTransfer dirty) {
            return changes.readBaked("bake", dirty).thenApply(this::withWrites);
        }

        @RegisterDataBridge private CompletionStage<DataObject> existing(DataTable table, DataObject input) {
            return changes.readBaked("buildSummary").thenApply(this::withWrites);
        }

        @RegisterDataBridge private CompletionStage<DataObject> once(DataTable table, DataObject input) {
            return changes.readBaked("bake").thenApply(this::withWrites);
        }

        @RegisterDataBridge private CompletionStage<DataObject> mixed(DataTable table, DataObject input,
                                                                       DirtyMarkTransfer dirty) {
            return table.getDataNode(KEY).thenCompose(node -> {
                var name = node.get().orElseThrow().get("name").map(field -> field.toJava(String.class)).orElseThrow();
                return changes.readBaked("bake", dirty).thenApply(reply -> {
                    if (reply.get("errorCode").isEmpty()) {
                        reply.put("alternate", true);
                        reply.put("name", name);
                    }
                    return withWrites(reply);
                });
            });
        }

        @RegisterDataBridge private CompletionStage<DataObject> denied(DataTable table, DataObject input) {
            return changes.readBaked("test:versioned#bake");
        }
    }

    @RegisterDatabase(value = "test:versioned", side = Side.SERVER) @Version("1")
    public static final class Versioned implements DataStorage, BakeFunction {
        private static final String CURRENT = "{\"value\":\"done:v2\"}";
        private static final String REPAIR = "server/repair.json";
        private final Path file = build.BAKE.resolve(FMLPaths.CONFIGDIR.get()).resolve(VERSIONED);
        private StorageChanges changes;

        @Override public boolean has(String key, Class<?> type, Class<?>... more) { return false; }
        @Override public void init(DataObject shared) {
            changes = shared.get(CHANGES).orElseThrow().toJava(StorageChanges.class);
        }
        @Override public boolean isValid() {
            try { return Files.readString(file).equals(CURRENT); }
            catch (IOException e) { return false; }
        }

        @Override @Bake(product = VERSIONED)
        public void bake(BakePort port) {
            try { Files.writeString(file, CURRENT); }
            catch (IOException e) { throw new UncheckedIOException(e); }
        }

        @Bake(product = REPAIR)
        private void repair(BakePort port) throws IOException {
            Files.writeString(build.BAKE.resolve(FMLPaths.CONFIGDIR.get()).resolve(REPAIR), "{\"repaired\":true}");
        }

        @RegisterDataBridge private CompletionStage<DataObject> versioned(DataTable table, DataObject input) {
            return changes.readBaked("bake").thenCombine(changes.readBaked("repair"), (version, repaired) -> {
                version.put("repaired", repaired.get("repaired").orElseThrow().toJava(Boolean.class));
                return version;
            });
        }
    }

    @RegisterDataHandle(KEY) @Version("1")
    public static final class Handle {
        public static DataHandle getHandle(DataTable table, DataObject request) {
            var bridges = table.bridges(KEY, Views.class);
            var versioned = table.bridges("test:versioned", Versioned.class);
            return table.handle(Map.of(
                    "raw", bridges.wrap("raw", () -> true, in -> in == null),
                    "name", bridges.wrap("name", () -> true, in -> in != null),
                    "baked", bridges.wrap("baked", () -> true, in -> in == null),
                    "existing", bridges.wrap("existing", () -> true, in -> in == null),
                    "once", bridges.wrap("once", () -> true, in -> in == null),
                    "missing", bridges.wrap("missing", () -> true, in -> in == null),
                    "report", bridges.wrap("report", () -> true, in -> in == null),
                    "versioned", versioned.wrap("versioned", () -> true, in -> in == null),
                    "mixed", bridges.wrap("mixed", () -> true, in -> in == null),
                    "denied", bridges.wrap("denied", () -> true, in -> in == null)));
        }
    }

    private static WorldAccounts world() {
        var root = new CompoundTag();
        root.putUUID("system", UUID.randomUUID());
        var players = new CompoundTag();
        var accounts = new ListTag();
        for (var player : List.of(A, B)) {
            var id = UUID.randomUUID();
            players.putUUID(player.toString(), id);
            var account = new CompoundTag();
            account.putUUID("id", id);
            accounts.add(account);
        }
        root.put("players", players);
        root.put("accounts", accounts);
        return WorldAccounts.read(root, null);
    }

    private static DataObject data(Map<String, ?> fields) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(fields);
    }
    private static DataHandle handle(UUID player) {
        return ServerAccountManager.getInstance().call((CallIdentity.PlayerIdentity) () -> player, KEY, null);
    }
    private static DataObject await(CompletionStage<DataObject> stage) throws Exception {
        return stage.toCompletableFuture().get(10, TimeUnit.SECONDS);
    }
    private static DataObject read(DataHandle handle, String key) throws Exception { return await(handle.get(key, null)); }
    private static boolean dirty(DataHandle handle, String key) {
        return handle.getBridges().get(key).getDirtyMark().getAsBoolean();
    }
    private static void check(boolean ok, String message) { if (!ok) throw new AssertionError(message); }
    private static void expect(DataObject reply, String text, long writes) {
        check(text.equals(reply.get("value").map(field -> field.toJava(String.class)).orElse(""))
                        && reply.get("writes").map(field -> field.toJava(Long.class)).orElse(-1L) == writes,
                "expected " + text + " after " + writes + " writes, got " + reply.values().keySet()
                        + " " + reply.get("errorCode").map(field -> field.toJava(String.class)));
    }

    private static void verify() throws Exception {
        var a = handle(A);
        var b = handle(B);
        await(a.get("name", data(Map.of("name", "A"))));
        await(b.get("name", data(Map.of("name", "B"))));
        expect(read(a, "raw"), "first", 0);
        check(!Files.exists(product), "raw bridge started generation");
        var missing = read(a, "missing");
        check("NO_READER".equals(missing.get("errorCode").orElseThrow().toJava(String.class))
                && Files.notExists(product.resolveSibling("unknown.writeonly")), "writer-only suffix accepted");
        check(constructed.get() == 0, "scan, install or unrelated bridge instantiated the reader");
        expect(read(a, "existing"), "done:ready", 0);
        check(constructed.get() == 1, "first call did not load the registered reader");
        var version = read(b, "versioned");
        check("done:v2".equals(version.get("value").orElseThrow().toJava(String.class))
                        && version.get("repaired").orElseThrow().toJava(Boolean.class),
                "JSON reader, parser failure recovery or same-key isolation failed");
        check("UNKNOWN_BAKE".equals(read(a, "denied").get("errorCode").map(field -> field.toJava(String.class)).orElse("")), "accepted a qualified key from another storage");
        var first = a.get("baked", null);
        if (!started.await(6, TimeUnit.SECONDS)) {
            var status = await(first);
            throw new AssertionError("did not generate " + status.values().keySet()
                    + " " + status.get("errorCode").map(value -> value.toJava(String.class)));
        }
        var pending = new ArrayList<CompletionStage<DataObject>>();
        try {
            for (int i = 0; i < 24; i++) pending.add((i % 2 == 0 ? a : b).get("mixed", null));
            check(!first.toCompletableFuture().isDone(), "read finished before generation");
            expect(read(b, "raw"), "first", 1);
        } finally { resume.countDown(); }
        var one = await(first);
        expect(one, "done:first", 1);
        check(one.get("alternate").isEmpty() && one.get("name").isEmpty(), "private fields leaked");
        for (int i = 0; i < pending.size(); i++) {
            var view = await(pending.get(i));
            expect(view, "done:first", 1);
            check(view.get("alternate").map(field -> field.toJava(Boolean.class)).orElse(false)
                    && (i % 2 == 0 ? "A" : "B").equals(view.get("name").map(field -> field.toJava(String.class)).orElse("")), "mixed account mismatch");
            view.put("value", "changed");
        }
        Thread.sleep(400);
        check(!dirty(a, "raw") && !dirty(a, "mixed") && !dirty(b, "mixed") && !dirty(a, "baked"),
                "initial publication marked a bridge dirty");
        expect(read(a, "baked"), "done:first", 1);
        expect(read(a, "once"), "done:first", 1);
        Files.writeString(source, "second");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        while (!dirty(a, "baked") || !dirty(b, "mixed")) {
            check(System.nanoTime() < deadline, "missing bridge notification");
            Thread.sleep(10);
        }
        check(!dirty(a, "once") && !dirty(a, "raw") && !dirty(b, "raw"), "unsubscribed bridge was invalidated");
        expect(read(b, "raw"), "second", 1);
        expect(read(a, "baked"), "done:second", 2);
        Files.delete(product);
        expect(read(a, "baked"), "done:second", 3);
        Files.writeString(product, "truncated");
        expect(read(a, "baked"), "done:second", 4);
        Files.writeString(source, "fail");
        Files.delete(product);
        var failed = read(a, "mixed");
        check("BAKE_FAILED".equals(failed.get("errorCode").map(field -> field.toJava(String.class)).orElse("")) && failed.get("name").isEmpty()
                && Files.notExists(product), "failed generation published a partial product or raw data");
        Files.writeString(source, "retry");
        expect(read(a, "baked"), "done:retry", 6);
        Thread.sleep(400);
        check(!dirty(a, "baked") && !dirty(a, "raw"), "self notification or unrelated dirty mark");

        // 启动扫描遇到空成品，读桥同时请求同一个键。只生成一次，后续按路径、键检查均应命中。
        var backend = ServerBackend.getInstance();
        var system = new CallIdentity.SystemIdentity() {};
        Files.writeString(product.resolveSibling("unknown.writeonly"), "not readable");
        var scan = backend.function(system, "bake");
        check(scanning.await(6, TimeUnit.SECONDS), "empty file passed startup validation");
        var reading = a.get("report", null);
        publish.countDown();
        check(await(scan).values().isEmpty(), "startup failed");
        expect(await(reading), "done:report-1", 6);
        var batch = "bake {\"request\":[\"test:views#buildReport\",\"server/report.txt\"]}";
        check(await(backend.function(system, batch)).values().isEmpty(), "batch did not find product");
        expect(read(b, "report"), "done:report-1", 6);
        check(constructed.get() == 1, "same-side products did not share the selected reader");
        check(!dirty(a, "raw") && !dirty(a, "report"), "scan dirtied an unrelated or current reader");
    }

    public static void main(String[] args) throws Exception {
        var config = Files.createTempDirectory("commandsystem-read-baked-");
        FMLPaths.loadAbsolutePaths(config);
        source = Files.writeString(config.resolve("input.txt"), "first");
        product = build.BAKE.resolve(FMLPaths.CONFIGDIR.get()).resolve(VIEW);
        Files.createDirectories(product.getParent());
        Files.writeString(build.BAKE.resolve(FMLPaths.CONFIGDIR.get()).resolve(READY), "done:ready");
        Files.createFile(product.resolveSibling("report.txt"));
        Files.writeString(build.BAKE.resolve(FMLPaths.CONFIGDIR.get()).resolve(VERSIONED), "{\"value\":\"done:v1\"}");
        Files.writeString(product.resolveSibling("repair.json"), "{");
        var rules = RegistryScan.rules();
        RegistryScan.scan(VersionRegistrationCheck.read(Views.class, Versioned.class, Handle.class, BakeBackendImpl.class,
                        OldReader.class, ProductReader.class, WriteOnly.class, JsonFileReader.class),
                Dist.CLIENT, "baked-read", rules);
        RegistryScan.registerMembers(rules, Dist.CLIENT);
        var services = new TestFileServices();
        try (services) {
            ServerAccountManager.Lifecycle.start(null, world(), ignored -> {});
            ServerBackend.Lifecycle.start(Runnable::run, System::nanoTime);
            try { verify(); }
            finally {
                resume.countDown();
                publish.countDown();
                ServerBackend.Lifecycle.stop();
                ServerAccountManager.Lifecycle.stop();
            }
        }
        System.out.println("BakedReadCheck passed: lazy codec, suffix and version, NO_READER, optional dirty mark, recovery");
    }
}
