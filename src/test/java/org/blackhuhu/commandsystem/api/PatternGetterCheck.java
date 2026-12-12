package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLPaths;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.DatabaseMethodRegister;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static java.nio.charset.StandardCharsets.UTF_8;

/** 真实扫描文件处理声明，在同一个临时游戏目录中先后启动两个独立数据库。 */
public final class PatternGetterCheck {
    private static final DataObject EMPTY = DataObjectTypeRegister.builtins().create().builder().build();
    private static final String MAIN = "pages/main.html";
    private static final String HELP = "pages/help/index.html";
    private static final String PATTERN = "pages/.*[.]html";
    private static final AtomicInteger VERSIONS = new AtomicInteger();
    private static final AtomicInteger CREATED = new AtomicInteger();
    private static Cache currentCache;

    private record Revision(long value) implements Stamp {
        @Override public boolean same(Stamp other) { return other != null && other.value() == value; }
    }

    private record Frame(FileSource.Identity identity, Stamp stamp, String text) implements FileSource.Snapshot {
        @Override public byte[] bytes() { return text.getBytes(UTF_8); }
    }

    /** 同一路径只创建一个缓存来源。重开后对象及运行期戳改变，内容指纹保持稳定。 */
    private static final class Asset implements Cache.PersistentSource<FileSource.Snapshot>, FileSource.Identity {
        private static final class Watch {
            int pending;
            boolean active;
        }

        private final String path;
        private final Map<DirtyMarkTransfer, Watch> watches = new WeakHashMap<>();
        final AtomicInteger loads = new AtomicInteger();
        private volatile Frame frame;

        Asset(String path, String text) {
            this.path = path;
            write(text);
        }

        void write(String text) {
            List<DirtyMarkTransfer> targets;
            synchronized (this) {
                frame = new Frame(this, new Revision(VERSIONS.incrementAndGet()), text);
                targets = watches.keySet().stream().filter(this::watching).toList();
            }
            targets.forEach(DirtyMarkTransfer::markDirty);
        }

        synchronized boolean watching(DirtyMarkTransfer dirty) {
            var watch = watches.get(dirty);
            return watch != null && watch.active;
        }

        synchronized void unwatch(DirtyMarkTransfer dirty) { watches.remove(dirty); }

        @Override public String key() { return "asset:" + path; }
        @Override public Stamp stamp() { return frame.stamp(); }
        @Override public String fingerprint(Stamp expected) throws IOException {
            var value = frame;
            if (!value.stamp().same(expected)) throw new IOException("来源已有新版本");
            return value.text();
        }

        @Override public CompletionStage<FileSource.Snapshot> load(Stamp expected) {
            loads.incrementAndGet();
            var value = frame;
            if (!value.stamp().same(expected)) return CompletableFuture.failedFuture(new IOException("读取已过期"));
            return CompletableFuture.completedFuture(value);
        }

        synchronized <T> CompletionStage<T> request(DirtyMarkTransfer dirty, Supplier<CompletionStage<T>> action) {
            var captured = frame;
            var watch = dirty == null ? null : watches.computeIfAbsent(dirty, ignored -> new Watch());
            if (watch != null) watch.pending++;
            return action.get().whenComplete((value, failure) -> {
                synchronized (this) {
                    if (watch != null) {
                        if (failure == null && frame == captured) watch.active = true;
                        if (--watch.pending == 0 && !watch.active) watches.remove(dirty, watch);
                    }
                    if (failure == null && frame != captured) throw new IllegalStateException("交付已过期");
                }
            });
        }
    }

    private static final class Pause {
        final CompletableFuture<Void> entered = new CompletableFuture<>();
        final CompletableFuture<Void> resume = new CompletableFuture<>();

        void block() {
            entered.complete(null);
            resume.orTimeout(10, TimeUnit.SECONDS).join();
        }
    }

    @Version("1") @RegisterDatabase(key = "asset", side = Side.CLIENT)
    private static final class Source implements Module, FileSource.Indexed {
        private final Cache cache = currentCache;
        private final Map<String, Asset> files = new ConcurrentHashMap<>();
        private final CountDownLatch warmed = new CountDownLatch(2);
        private final AtomicInteger html = new AtomicInteger();
        private final AtomicInteger preview = new AtomicInteger();
        private final AtomicInteger length = new AtomicInteger();
        private final AtomicInteger plain = new AtomicInteger();
        private volatile Pause pause;

        Source() {
            CREATED.incrementAndGet();
            files.put(MAIN, new Asset(MAIN, "home"));
            files.put(HELP, new Asset(HELP, "help"));
            files.put("other/pages/main.html", new Asset("other/pages/main.html", "wrong prefix"));
            files.put("pages/main.html.bak", new Asset("pages/main.html.bak", "wrong suffix"));
        }

        @Override public Iterable<String> fileKeys() { return List.copyOf(files.keySet()); }

        @Override public CompletionStage<Snapshot> readFile(String key, DirtyMarkTransfer dirty) {
            var asset = files.get(key);
            if (asset == null) return CompletableFuture.failedFuture(new IOException(key));
            return asset.request(dirty, () -> cache.read(asset));
        }

        @Override public <T> CompletionStage<T> bakeFile(String key, Cache.Baker<Snapshot, T> baker,
                                                         DirtyMarkTransfer dirty) {
            var asset = files.get(key);
            if (asset == null) return CompletableFuture.failedFuture(new IOException(key));
            return asset.request(dirty, () -> cache.bake(asset, baker)).thenApply(value -> {
                if (dirty == null && (key.equals(MAIN) || key.equals(HELP))) warmed.countDown();
                return value;
            });
        }

        @Override public void unwatchFile(String key, DirtyMarkTransfer dirty) {
            var asset = files.get(key);
            if (asset != null) asset.unwatch(dirty);
        }

        @Bake
        @DataGetter(key = "html", pattern = PATTERN, side = Side.CLIENT)
        private DataObject html(Snapshot file) {
            html.incrementAndGet();
            Pause gate = pause;
            if (gate != null) gate.block();
            String text = new String(file.bytes(), UTF_8);
            if (text.equals("!")) throw new IllegalArgumentException("模拟解析失败");
            return EMPTY.with("body", text);
        }

        @Bake(preload = false)
        @DataGetter(key = "preview", pattern = PATTERN, side = Side.CLIENT)
        private DataObject preview(Snapshot file) {
            preview.incrementAndGet();
            return EMPTY.with("body", "preview " + new String(file.bytes(), UTF_8));
        }

        @Bake(preload = false, persistent = false)
        @DataGetter(key = "length", pattern = PATTERN, side = Side.CLIENT)
        private DataObject length(Snapshot file) {
            length.incrementAndGet();
            return EMPTY.with("size", file.bytes().length);
        }

        @DataGetter(key = "plain", pattern = PATTERN, side = Side.CLIENT)
        private DataObject plain(Snapshot file) {
            plain.incrementAndGet();
            return EMPTY.with("body", new String(file.bytes(), UTF_8));
        }

        @Override public void init(DataObject data) {}
        @Override public void saveOnRelease() {}
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
        @Override public boolean release(String key) { return false; }
    }

    public static void main(String[] args) throws Exception {
        var game = Files.createTempDirectory("pattern-getter-");
        try {
            FMLPaths.loadAbsolutePaths(game);
            run(false);
            run(true);
        } finally {
            currentCache = null;
            try (var paths = Files.walk(game)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        System.out.println("PatternGetterCheck OK");
    }

    private static void run(boolean reopened) throws Exception {
        int before = CREATED.get();
        var bridge = new DatabaseMethodRegister();
        AutoRegistry.scan(VersionRegistrationCheck.read(Source.class), Dist.CLIENT, "test",
                Map.of(RegisterDatabase.class.getName(), bridge));
        try (var db = new DatabaseRegistryImpl()) {
            bridge.install(Side.CLIENT, db);
            db.init(EMPTY);
            currentCache = db.cache();
            check(CREATED.get() == before && db.bakeProgress("asset").isEmpty(), "登记和初始化不构造来源");
            var source = (Source) db.get("asset", FileSource.class).orElseThrow();
            check(source.warmed.await(10, TimeUnit.SECONDS), "首次就绪未完成两个匹配文件的预热");
            int misses = reopened ? 0 : 1;
            var main = source.files.get(MAIN);
            check(source.html.get() == 2 * misses && main.loads.get() == misses
                    && source.files.get(HELP).loads.get() == misses, "仅首次启动解析匹配文件，重开直接复用成品");
            check(source.preview.get() == 0 && source.length.get() == 0, "关闭预热的处理方法只能按需执行");
            var args = EMPTY.with("path", MAIN);
            for (var invalid : List.of(EMPTY, args.with("extra", true), EMPTY.with("path", 17),
                    EMPTY.with("path", "other/pages/main.html"), EMPTY.with("path", "pages/main.html.bak"))) {
                reject(db.read("asset:html", invalid));
            }
            check(source.files.get("other/pages/main.html").loads.get() == 0
                    && source.files.get("pages/main.html.bak").loads.get() == 0, "预热和读取都必须完整匹配路径");
            var mark = new DirtyMarkTransfer();
            check(get(db.read("asset:html", args, mark)).getString("body").equals("home")
                    && source.html.get() == 2 * misses && main.watching(mark), "成品命中仍登记原标记");
            check(get(db.read("asset:preview", args)).getString("body").equals("preview home")
                    && source.preview.get() == misses && main.loads.get() == misses, "同文件的两种持久成品分别命中");
            check(get(db.read("asset:length", args)).getInt("size") == 4
                    && get(db.read("asset:length", args)).getInt("size") == 4
                    && source.length.get() == 1 && main.loads.get() == 1, "关闭持久化后每次启动只计算一次");
            check(new String(get(db.readFile(main.key(), null)).bytes(), UTF_8).equals("home"), "文件入口仍返回原文");
            db.unwatchFile(main.key(), mark);
            check(!main.watching(mark), "通过完整文件键解除处理方法的监听");
            check(get(db.read("asset:plain", args, mark)).getString("body").equals("home")
                    && get(db.read("asset:plain", args)).getString("body").equals("home")
                    && source.plain.get() == 2 && main.watching(mark), "不标注 Bake 时每次处理原文并保留监听");
            source.files.put("pages/alias.html", main);
            get(db.read("asset:plain", EMPTY.with("path", "pages/alias.html"), mark));
            db.unwatchFile("asset:pages/alias.html", mark);
            check(main.watching(mark), "处理方法返回结果后仍按原文身份合并路径别名");
            db.unwatchFile(main.key(), mark);
            if (!reopened) {
                changes(db, source);
                concurrent(db, source);
            }
        }
    }

    private static void changes(DatabaseRegistryImpl db, Source source) throws Exception {
        var added = new Asset("pages/late.html", "new");
        source.files.put(added.path, added);
        var mark = new DirtyMarkTransfer();
        var args = EMPTY.with("path", added.path);
        check(added.loads.get() == 0 && get(db.read("asset:html", args, mark)).getString("body").equals("new")
                && source.html.get() == 3, "预热后新增的文件首次请求时补烘");
        added.write("!");
        check(mark.isDirty() && source.html.get() == 3, "变更只置脏，不主动重算");
        reject(db.read("asset:html", args, mark));
        check(added.watching(mark) && !db.markCleanIfCurrent(mark) && mark.isDirty(), "处理失败保留订阅且不能确认");
        added.write("fixed");
        check(get(db.read("asset:html", args, mark)).getString("body").equals("fixed")
                && mark.isDirty() && db.markCleanIfCurrent(mark) && !mark.isDirty(), "恢复后重算并由调用方确认");
        get(db.read("asset:preview", args, mark));
        added.write("changed");
        get(db.read("asset:html", args, mark));
        check(!db.markCleanIfCurrent(mark) && mark.isDirty(), "同文件另一份成品尚未交付，不能置净");
        get(db.read("asset:preview", args, mark));
        check(db.markCleanIfCurrent(mark) && !mark.isDirty(), "同一标记的两种成品均已更新");
        db.unwatchFile(added.key(), mark);
        added.write("ignored");
        check(!mark.isDirty(), "解除后停止转发文件变化");

        added.write("!");
        get(db.read("asset:plain", args, mark));
        reject(db.read("asset:html", args, mark));
        check(!db.markCleanIfCurrent(mark), "首次处理失败不能确认当轮");
        added.write("plain only");
        get(db.read("asset:plain", args, mark));
        check(db.markCleanIfCurrent(mark), "首次失败的新方法不应阻止原有订阅的下一轮确认");
        db.unwatchFile(added.key(), mark);
    }

    private static void concurrent(DatabaseRegistryImpl db, Source source) throws Exception {
        var asset = new Asset("pages/shared.html", "first");
        source.files.put(asset.path, asset);
        var args = EMPTY.with("path", asset.path);
        var a = new DirtyMarkTransfer();
        var b = new DirtyMarkTransfer();
        int before = source.html.get();
        var gate = new Pause();
        source.pause = gate;
        var left = db.read("asset:html", args, a);
        get(gate.entered);
        var right = db.read("asset:html", args, b);
        check(!left.toCompletableFuture().isDone() && !right.toCompletableFuture().isDone(), "两个请求同时等待成品");
        gate.resume.complete(null);
        check(get(left).getString("body").equals("first") && get(right).getString("body").equals("first")
                && source.html.get() == before + 1 && asset.loads.get() == 1
                && asset.watching(a) && asset.watching(b), "同版并发共享一次烘焙，分别登记原标记");

        asset.write("stale");
        check(a.isDirty() && b.isDirty(), "合并计算后两个调用方都应收到变化");
        var delayed = new Pause();
        source.pause = delayed;
        var stale = db.read("asset:html", args, a);
        get(delayed.entered);
        asset.write("latest");
        source.pause = null;
        delayed.resume.complete(null);
        reject(stale);
        check(!db.markCleanIfCurrent(a) && a.isDirty(), "处理中被替换的旧结果不得确认");
        check(get(db.read("asset:html", args, a)).getString("body").equals("latest")
                && db.markCleanIfCurrent(a) && !a.isDirty() && b.isDirty(), "重试只交付最新版本并独立确认");
        db.unwatchFile(asset.key(), a);
        db.unwatchFile(asset.key(), b);
    }

    private static <T> T get(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    private static void reject(CompletionStage<?> stage) throws Exception {
        try {
            get(stage);
            throw new AssertionError("无效请求或解析失败应异常完成");
        } catch (ExecutionException expected) {
            check(expected.getCause() != null, "应保留失败原因");
        }
    }

    private static void check(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }
}
