package org.blackhuhu.commandsystem.subsystem.database.cache;

import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache.Key;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache.Published;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheStore;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType.Definition;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType.Loaded;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.blackhuhu.commandsystem.util.Side.CLIENT;
import static org.blackhuhu.commandsystem.util.Side.SERVER;

/** 本地文件任务经数据库发布。使用工作队列自身的顺序等待完成，无须依赖轮询间隔。 */
public final class CacheBatchCheck {
    private static final DataObjectCodec CODEC = DataObjectTypeRegister.builtins().create();
    private static final Definition FILES = new Definition("test.file", 1);
    private static final Definition STARTUP = new Definition("test.start", 1);
    private static final String CARD_FILE = "a.source", MODEL_FILE = "models/z.source";
    private static final Key CARD = new Key(FILES.type(), "card");
    private static final Key MODEL = new Key(FILES.type(), "model");
    private static final Key ONCE = new Key(STARTUP.type(), "once");

    private static final class Session implements AutoCloseable {
        final Thread main = Thread.currentThread();
        final List<String> log = new ArrayList<>();
        final CountDownLatch baked = new CountDownLatch(1), resume = new CountDownLatch(1);
        final DatabaseRegistryImpl db = new DatabaseRegistryImpl();
        final ResourceCacheRuntime runtime;
        final ResourceCacheStore store;
        final ResourceCache cache;

        Session(Path root) {
            this(root, false);
        }

        Session(Path root, boolean sendModel) {
            var rules = new ResourceCacheRegistryImpl(CLIENT, root, CODEC);
            var paths = Pattern.compile(sendModel ? Pattern.quote(CARD_FILE) : ".+\\.source");
            rules.senderPort(CLIENT, "test", "1", true).registerSender(paths, new Task(FILES));
            if (sendModel) rules.senderPort(SERVER, "test", "1", true)
                    .registerSender(Pattern.compile(Pattern.quote(MODEL_FILE)), new Task(FILES));
            rules.senderPort(CLIENT, "test", "1", false).registerSender(Pattern.compile("once.txt"), new Task(STARTUP));
            var readers = rules.receiverPort(CLIENT, "test", "1");
            readers.registerReceiver(FILES, String.class, this::read);
            readers.registerReceiver(STARTUP, String.class, this::read);
            runtime = new ResourceCacheRuntime(root, rules, CODEC);
            db.attachResourceCache(runtime);
            db.registerDatabaseMethod(ResourceCache.KEY, new ModuleHandle<>(ResourceCacheImpl.class));
            runtime.start();
            store = rules.sender(CLIENT, FILES.type()).store();
            cache = db.get(ResourceCache.KEY, ResourceCache.class).orElseThrow();
        }

        private void event(String event) {
            check(Thread.currentThread() != main, "主线程执行文件任务 " + event);
            log.add(event);
        }

        private final class Task implements ResourceCacheType {
            private final Definition format;

            Task(Definition format) { this.format = format; }
            @Override public Definition definition() { return format; }

            @Override public Entry submit(String path, SourceFiles sources) throws IOException {
                event("plan " + path);
                return switch (path) {
                    case CARD_FILE -> new Entry(CARD.id(), path, Set.of(), Set.of(MODEL));
                    case MODEL_FILE -> {
                        String mode = text(sources.open("mode.cfg"));
                        denied(() -> sources.open("cache/server/old.source"));
                        denied(() -> sources.open("../outside"));
                        yield new Entry(MODEL.id(), path, Set.of("shade.txt"), mode.equals("cycle") ? Set.of(CARD) : Set.of());
                    }
                    case "once.txt" -> new Entry(ONCE.id(), path, Set.of(), Set.of());
                    default -> throw new AssertionError("不应匹配缓存目录或后缀不同的文件 " + path);
                };
            }

            @Override public void bake(Entry entry, Inputs inputs, OutputStream output) throws IOException {
                event("bake " + entry.id());
                String value = text(inputs.openFile(entry.entryFile()));
                if (entry.id().equals(CARD.id())) {
                    String child = text(inputs.openDependency(MODEL));
                    check(inputs.dependency(MODEL).equals(ResourceCacheRuntime.artifact(FILES, child.getBytes(UTF_8))),
                            "依赖版本与正文不一致");
                    value += "/" + child;
                } else if (entry.id().equals(MODEL.id())) {
                    denied(() -> inputs.openFile("mode.cfg"));
                    denied(() -> inputs.openDependency(CARD));
                    try {
                        value += "/" + text(inputs.openFile("shade.txt"));
                    } catch (FileNotFoundException missing) {
                        value += "/default";
                    }
                }
                output.write(value.getBytes(UTF_8));
                if (value.startsWith("fail/")) throw new IOException("模拟烘焙写入后失败");
                if (value.startsWith("pause/")) {
                    baked.countDown();
                    try {
                        check(resume.await(10, TimeUnit.SECONDS), "等待输入变化超时");
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IOException(interrupted);
                    }
                }
            }
        }

        private Loaded<String> read(Key key, InputStream input) throws IOException {
            event("read " + key.id());
            String value = new String(input.readAllBytes(), UTF_8);
            if (value.startsWith("invalid/")) throw new IOException("模拟成品解码失败");
            return new Loaded<>(value, CODEC.builder().put("label", value).build());
        }

        /** 让先排队的扫描完成，再由主线程一次性发布。 */
        void await() throws Exception { runtime.submit(() -> null).get(10, TimeUnit.SECONDS); }

        void refresh() throws Exception {
            log.clear();
            runtime.refresh();
            await();
            runtime.tick();
        }

        Published<String> get(Key key) {
            var item = cache.current(key, String.class, null).orElseThrow(() -> new AssertionError("未发布 " + key + log));
            check(item.value().equals(item.fields().getString("label")), "对象和业务快照未一起更新");
            return item;
        }

        Optional<ResourceCacheStore.Memo> memo(String path) throws Exception {
            return runtime.submit(() -> store.lookup(path)).get(10, TimeUnit.SECONDS);
        }

        @Override public void close() { db.close(); }
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("commandsystem-cache-batch-").toRealPath();
        try {
            Files.createDirectories(root.resolve("cache/server"));
            Files.createDirectories(root.resolve("models"));
            Files.writeString(root.resolve("cache/server/old.source"), "not an input");
            Files.writeString(root.resolve("backup.source.bak"), "wrong suffix");
            Files.writeString(root.resolve(CARD_FILE), "shop");
            Files.writeString(root.resolve(MODEL_FILE), "wood");
            Files.writeString(root.resolve("mode.cfg"), "normal");
            Files.writeString(root.resolve("once.txt"), "first");
            var initial = firstRun(root);
            restart(root, initial);
            childChangesDuringParentBake(root);
            Files.writeString(root.resolve(CARD_FILE), "shop");
            try (var session = new Session(root, true)) {
                session.await();
                session.runtime.tick();
                check(session.get(CARD).value().equals("shop/iron/blue") && session.runtime.outgoing().containsKey(MODEL)
                        && session.cache.current(MODEL, String.class, null).isEmpty(), "跨端成品可做源端依赖，但不应在本端发布");
            }
            System.out.println("CacheBatchCheck passed");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static Published<String> firstRun(Path root) throws Exception {
        var mark = new DirtyMarkTransfer();
        ResourceCache expired;
        Published<String> result;
        try (var session = new Session(root)) {
            expired = session.cache;
            session.await();
            check(expired.current(CARD, String.class, mark).isEmpty() && !mark.isDirty(), "工作线程提前发布");
            session.runtime.tick();
            check(mark.markClean() && session.get(CARD).value().equals("shop/wood/default"), "首次发布未通知");
            check(session.log.equals(List.of("plan " + CARD_FILE, "plan " + MODEL_FILE, "plan once.txt",
                    "bake model", "read model", "bake card", "read card", "bake once", "read once")), session.log.toString());
            var plan = session.memo(MODEL_FILE).orElseThrow().inputs();
            var parent = session.memo(CARD_FILE).orElseThrow().inputs();
            check(plan.getInt("files") == 3 && parent.getInt("dependencies") == 1
                    && parent.getObject("d0").getString("hash").equals(session.get(MODEL).artifact().sha256()),
                    "提交时读取的文件、缺失可选文件或依赖成品版本未记录");
            Files.writeString(root.resolve("once.txt"), "second");
            session.refresh();
            check(session.log.isEmpty() && !mark.isDirty() && session.get(ONCE).value().equals("first"),
                    "无变化重烘焙或关闭监听仍更新");
            var modelMark = new DirtyMarkTransfer();
            session.cache.current(MODEL, String.class, modelMark).orElseThrow();
            Files.writeString(root.resolve("mode.cfg"), "changed");
            session.refresh();
            check(session.log.equals(List.of("plan " + MODEL_FILE, "bake model", "read model"))
                    && !mark.isDirty() && !modelMark.isDirty(), "计划输入变化但正文不变 " + session.log);
            var old = session.get(CARD);
            Files.writeString(root.resolve("shade.txt"), "red");
            session.runtime.refresh();
            session.await();
            check(session.get(CARD).artifact().equals(old.artifact()) && !mark.isDirty(), "主线程发布前替换了快照");
            session.runtime.tick();
            result = session.get(CARD);
            check(mark.markClean() && modelMark.markClean() && result.value().equals("shop/wood/red"), "可选文件出现未更新依赖链");
            check(expired.get(CARD, old.artifact(), String.class).isEmpty()
                    && expired.get(CARD, result.artifact(), String.class).orElseThrow().equals(result.value()), "确切版本查询错误");
        }
        try {
            expired.current(CARD, String.class, null);
            throw new AssertionError("已释放的数据库入口仍可读取");
        } catch (IllegalStateException expected) {
            return result;
        }
    }

    private static void restart(Path root, Published<String> initial) throws Exception {
        var mark = new DirtyMarkTransfer();
        try (var session = new Session(root)) {
            session.await();
            session.runtime.tick();
            check(session.log.equals(List.of("plan once.txt", "read model", "read card", "bake once", "read once"))
                    && session.get(ONCE).value().equals("second"), "重启未复用有效记录或未检查启动项 " + session.log);
            check(session.cache.current(CARD, String.class, mark).orElseThrow().artifact().equals(initial.artifact()),
                    "重启复用了错误成品");
            var model = session.get(MODEL);
            for (String broken : List.of("fail", "invalid")) {
                Files.writeString(root.resolve(MODEL_FILE), broken);
                session.refresh();
                check(session.log.contains("bake model") && !session.log.contains("bake card"), "依赖失败后仍烘焙父项");
                check(!mark.isDirty() && session.get(CARD).artifact().equals(initial.artifact())
                        && session.get(MODEL).artifact().equals(model.artifact())
                        && session.memo(MODEL_FILE).orElseThrow().artifact().equals(model.artifact()), "失败时覆盖旧成品");
            }
            Files.writeString(root.resolve(MODEL_FILE), "pause");
            session.runtime.refresh();
            try {
                check(session.baked.await(10, TimeUnit.SECONDS), "烘焙没有到达提交前的等待点");
                Files.writeString(root.resolve(MODEL_FILE), "stone");
            } finally {
                session.resume.countDown();
            }
            session.await();
            session.runtime.tick();
            check(!mark.isDirty() && session.memo(MODEL_FILE).orElseThrow().artifact().equals(model.artifact()),
                    "烘焙期间输入变化，迟到的结果覆盖原索引");
            Files.writeString(root.resolve("mode.cfg"), "cycle");
            session.refresh();
            check(!mark.isDirty() && !session.log.contains("bake model") && !session.log.contains("bake card"),
                    "循环依赖仍被执行");
            Files.writeString(root.resolve("mode.cfg"), "fixed");
            session.refresh();
            check(mark.markClean() && session.get(CARD).value().equals("shop/stone/red"), "修复后没有重试");
            Files.delete(root.resolve(CARD_FILE));
            session.refresh();
            check(mark.markClean() && session.cache.current(CARD, String.class, null).isEmpty()
                    && session.memo(CARD_FILE).isEmpty() && session.get(MODEL).value().equals("stone/red"), "撤回影响其他成品");
            session.refresh();
            check(!mark.isDirty() && session.log.isEmpty(), "撤回后重复通知");
        }
    }

    private static void childChangesDuringParentBake(Path root) throws Exception {
        Files.writeString(root.resolve(CARD_FILE), "forge");
        Files.writeString(root.resolve(MODEL_FILE), "brick");
        Files.writeString(root.resolve("shade.txt"), "blue");
        try (var session = new Session(root)) {
            session.await();
            session.runtime.tick();
            var mark = new DirtyMarkTransfer();
            var old = session.cache.current(CARD, String.class, mark).orElseThrow();
            check(old.value().equals("forge/brick/blue"), "父项初始内容不匹配");

            // 仅修改父入口，确保子任务命中旧成品。父任务读取子成品并写完输出后，才修改子入口。
            Files.writeString(root.resolve(CARD_FILE), "pause");
            session.runtime.refresh();
            try {
                check(session.baked.await(10, TimeUnit.SECONDS), "父任务未到达提交前的等待点");
                Files.writeString(root.resolve(MODEL_FILE), "iron");
            } finally {
                session.resume.countDown();
            }
            session.await();
            session.runtime.tick();
            check(!mark.isDirty() && session.get(CARD).artifact().equals(old.artifact())
                    && session.memo(CARD_FILE).orElseThrow().artifact().equals(old.artifact()),
                    "父任务提交时子入口已变化，过时结果覆盖了原发布或磁盘索引");
            session.refresh();
            check(mark.markClean() && session.get(CARD).value().equals("pause/iron/blue"),
                    "重新扫描后没有使用最新子成品恢复父任务");
        }
    }

    @FunctionalInterface private interface Open { InputStream open() throws IOException; }

    private static void denied(Open access) throws IOException {
        try (var stream = access.open()) {
            throw new AssertionError("意外读取未声明的输入 " + stream);
        } catch (IOException expected) {
            // 缓存目录、越界路径以及未登记的任务依赖都必须拒绝。
        }
    }

    private static String text(InputStream input) throws IOException {
        try (input) { return new String(input.readAllBytes(), UTF_8); }
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }
}
