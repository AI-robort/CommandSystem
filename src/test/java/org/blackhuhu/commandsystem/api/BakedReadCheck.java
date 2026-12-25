package org.blackhuhu.commandsystem.api;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLPaths;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataBridge;
import org.blackhuhu.commandsystem.api.database.cache.BakeFunction;
import org.blackhuhu.commandsystem.api.database.cache.BakePort;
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

/** 读取只走已签发的桥。外部文件改动和暂停生成用来模拟失效、并发等待与失败。 */
public final class BakedReadCheck {
    private static final String KEY = "test:views";
    private static final UUID A = UUID.randomUUID(), B = UUID.randomUUID();
    private static final CountDownLatch started = new CountDownLatch(1), resume = new CountDownLatch(1);
    private static Path source, product;

    @RegisterDatabase(KEY) @Version("1")
    public static final class Views implements DataStorage {
        private StorageChanges changes;
        private volatile int writes;
        @Override public boolean has(String key, Class<?> type, Class<?>... more) { return false; }
        @Override public void init(DataObject shared) {
            changes = shared.get(CHANGES).orElseThrow().toJava(StorageChanges.class);
        }

        private final BakeFunction recipe = new BakeFunction() {
            @Override public List<Path> getSources() { return List.of(source); }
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
        };

        private DataObject decode(Path file) throws IOException {
            String text = Files.readString(file);
            if (!text.startsWith("done:")) throw new IOException("corrupt product");
            return data(Map.of("value", text, "writes", (long) writes));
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
            return changes.readBaked(product, recipe, this::decode, dirty);
        }

        @RegisterDataBridge private CompletionStage<DataObject> existing(DataTable table, DataObject input) {
            return changes.readBaked(product.resolveSibling("ready.txt"), port -> {
                throw new AssertionError("prebuilt product was generated again");
            }, this::decode, null);
        }

        @RegisterDataBridge private CompletionStage<DataObject> versioned(DataTable table, DataObject input) {
            var file = product.resolveSibling("versioned.txt");
            return changes.readBaked(file, new BakeFunction() {
                @Override public boolean isValid() {
                    try { return Files.readString(file).equals("done:v2"); }
                    catch (IOException e) { return false; }
                }
                @Override public void bake(BakePort port) {
                    try { Files.writeString(file, "done:v2"); }
                    catch (IOException e) { throw new UncheckedIOException(e); }
                }
            }, this::decode, null);
        }

        @RegisterDataBridge private CompletionStage<DataObject> mixed(DataTable table, DataObject input,
                                                                       DirtyMarkTransfer dirty) {
            return table.getDataNode(KEY).thenCompose(node -> {
                var name = node.get().orElseThrow().get("name").map(field -> field.toJava(String.class)).orElseThrow();
                return changes.readBaked(product, recipe, file -> {
                    var reply = decode(file);
                    reply.put("alternate", true);
                    return reply;
                }, dirty).thenApply(reply -> {
                    if (reply.get("errorCode").isEmpty()) reply.put("name", name);
                    return reply;
                });
            });
        }

        @RegisterDataBridge private CompletionStage<DataObject> denied(DataTable table, DataObject input) {
            var other = build.BAKE.resolve(FMLPaths.CONFIGDIR.get()).resolve("client/private.txt");
            return changes.readBaked(other, recipe, this::decode, null);
        }
    }

    @RegisterDataHandle(KEY) @Version("1")
    public static final class Handle {
        public static DataHandle getHandle(DataTable table, DataObject request) {
            var bridges = table.bridges(KEY, Views.class);
            return table.handle(Map.of(
                    "raw", bridges.wrap("raw", () -> true, in -> in == null),
                    "name", bridges.wrap("name", () -> true, in -> in != null),
                    "baked", bridges.wrap("baked", () -> true, in -> in == null),
                    "existing", bridges.wrap("existing", () -> true, in -> in == null),
                    "versioned", bridges.wrap("versioned", () -> true, in -> in == null),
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
        expect(read(a, "existing"), "done:ready", 0);
        expect(read(b, "versioned"), "done:v2", 0);
        check("INVALID_PATH".equals(read(a, "denied").get("errorCode").map(field -> field.toJava(String.class)).orElse("")), "wrong side accepted");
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
        Files.writeString(source, "second");
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        while (!dirty(a, "baked") || !dirty(b, "mixed")) {
            check(System.nanoTime() < deadline, "missing bridge notification");
            Thread.sleep(10);
        }
        check(!dirty(a, "raw") && !dirty(b, "raw"), "ordinary bridge was invalidated");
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
    }

    public static void main(String[] args) throws Exception {
        var config = Files.createTempDirectory("commandsystem-read-baked-");
        FMLPaths.loadAbsolutePaths(config);
        source = Files.writeString(config.resolve("input.txt"), "first");
        product = build.BAKE.resolve(FMLPaths.CONFIGDIR.get()).resolve("server/view.txt");
        Files.createDirectories(product.getParent());
        Files.writeString(product.resolveSibling("ready.txt"), "done:ready");
        Files.writeString(product.resolveSibling("versioned.txt"), "done:v1");
        var rules = RegistryScan.rules();
        RegistryScan.scan(VersionRegistrationCheck.read(Views.class, Handle.class, BakeBackendImpl.class),
                Dist.CLIENT, "baked-read", rules);
        RegistryScan.registerMembers(rules, Dist.CLIENT);
        var services = new TestFileServices();
        try (services) {
            ServerAccountManager.Lifecycle.start(null, world(), ignored -> {});
            ServerBackend.Lifecycle.start(Runnable::run, System::nanoTime);
            try { verify(); }
            finally {
                resume.countDown();
                ServerBackend.Lifecycle.stop();
                ServerAccountManager.Lifecycle.stop();
            }
        }
        System.out.println("BakedReadCheck passed: raw, baked, mixed, single generation, dirty isolation, recovery");
    }
}
