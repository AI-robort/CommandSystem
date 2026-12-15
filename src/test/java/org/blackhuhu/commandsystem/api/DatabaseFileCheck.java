package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.DatabaseMethodRegister;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.blackhuhu.commandsystem.subsystem.database.FileSystemModule.filesOf;

/** 只模拟文件变化和异步交付，实际路由、存储释放及整组确认由数据库处理。 */
public final class DatabaseFileCheck {
    private static final String FIRST = "raw:demo:asset.bin";
    private static final String SECOND = "other:asset.bin";
    private static final DataGetter.File<Source> FILE = Source::readFile;
    private static final Cache.Baker<FileSource.Snapshot, Integer> LENGTH = file -> file.bytes().length;
    private static int created;

    private static class Plain implements Module {
        Plain() { created++; }
        @Override public void init(DataObject data) {}
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
        @Override public void saveOnRelease() {}
        @Override public boolean release(String key) { return false; }
    }

    private record Revision(long value) implements Stamp {
        @Override public boolean same(Stamp other) { return equals(other); }
    }

    private record Frame(FileSource.Identity identity, Stamp stamp) implements FileSource.Snapshot {
        @Override public byte[] bytes() { return new byte[]{1, 2, (byte) stamp.value()}; }
    }

    @Version("1") @RegisterFileMethod(parent = CommandSystemFiles.KEY, key = "raw", side = Side.COMMON)
    private static final class Source extends Plain implements FileSource {
        private final Map<String, Map<DirtyMarkTransfer, Boolean>> listeners = new HashMap<>();
        private final Map<String, Frame> frames = new HashMap<>();
        private CompletableFuture<Void> gate;
        private String lastKey;
        private DirtyMarkTransfer lastMark;

        private Frame frame(String path) {
            return frames.computeIfAbsent(path, ignored -> new Frame(new Identity() {}, new Revision(1)));
        }

        void change(String path) {
            Frame old = frame(path);
            frames.put(path, new Frame(old.identity(), new Revision(old.stamp().value() + 1)));
            listeners.getOrDefault(path, Map.of()).keySet().forEach(DirtyMarkTransfer::markDirty);
        }

        @Override public CompletionStage<Snapshot> readFile(String key, DirtyMarkTransfer dirty) {
            lastKey = key;
            lastMark = dirty;
            if (dirty != null) listeners.computeIfAbsent(key, ignored -> new WeakHashMap<>()).put(dirty, true);
            var captured = frame(key);
            if (gate == null) return CompletableFuture.completedFuture(captured);
            var pending = gate;
            gate = null;
            return pending.thenApply(ignored -> captured);
        }

        @Override public <T> CompletionStage<T> bakeFile(String key, Cache.Baker<Snapshot, T> baker,
                                                         DirtyMarkTransfer dirty) {
            return FILE.read(this, key, dirty).thenCompose(snapshot -> {
                try {
                    return CompletableFuture.completedFuture(baker.bake(snapshot));
                } catch (Exception ex) {
                    return CompletableFuture.failedFuture(ex);
                }
            });
        }

        @Override public void unwatchFile(String key, DirtyMarkTransfer dirty) {
            lastKey = key;
            lastMark = dirty;
            var targets = listeners.get(key);
            if (targets != null) targets.remove(dirty);
        }
    }

    public static void main(String[] args) throws Exception {
        var bridge = new DatabaseMethodRegister();
        AutoRegistry.scan(VersionRegistrationCheck.read(Source.class), Dist.CLIENT, "test",
                Map.of(RegisterDatabase.class.getName(), bridge, RegisterFileMethod.class.getName(), bridge));
        var empty = DataObjectTypeRegister.builtins().create().builder().build();
        try (var db = new DatabaseRegistryImpl(); var server = new DatabaseRegistryImpl()) {
            bridge.install(Side.CLIENT, db);
            bridge.install(Side.SERVER, server);
            db.registerDatabaseMethod("plain", () -> Plain.class);
            db.registerFileSource("other", () -> Source.class);
            db.init(empty);
            server.init(empty);
            var callbacks = new AtomicInteger();
            var mark = new DirtyMarkTransfer(callbacks::incrementAndGet);
            check(!server.isCommon(FIRST) && !db.supportsWatch(FIRST), "双端存储的文件获取方法不生成网络读取入口");
            reject(server.read(FIRST, empty));
            reject(db.read(FIRST, empty, mark));
            try {
                server.exposeCommon(FIRST);
                throw new AssertionError("不能把动态文件路径导出为 COMMON");
            } catch (IllegalArgumentException expected) {
                check(!server.isCommon(FIRST), "拒绝导出后不能留下跨端入口");
            }
            for (String key : new String[]{"raw", ":x", "raw:", "raw:  ", "unknown:x", "plain:x"}) {
                reject(db.readFile(key, mark));
                reject(db.bakeFile(key, LENGTH, mark));
            }
            db.unwatchFile(FIRST, mark);
            check(created == 0, "无效请求和解除监听不能构造模块");

            var first = result(db.readFile(FIRST, mark));
            check(created == 1, "首次读取只加载实际来源");
            Source raw = (Source) filesOf(db).get("raw", FileSource.class).orElseThrow();
            var actual = raw.frame("demo:asset.bin");
            check(first.identity() == actual.identity() && first.stamp().same(actual.stamp())
                    && Arrays.equals(first.bytes(), actual.bytes()), "读取应保留实际来源的身份、版本和原文");
            check("demo:asset.bin".equals(raw.lastKey) && raw.lastMark == mark, "只切第一个冒号并转交原标记");
            check(result(server.readFile(FIRST, null)).identity() != first.identity(), "两端只读各自的本地文件");
            check(result(db.readFile("raw:demo:another.bin", null)).identity() != first.identity(),
                    "不同文件即使版本戳相等也有独立身份");
            check(result(db.bakeFile(SECOND, LENGTH, mark)) == 3, "应返回调用方指定的烘焙结果");
            Source other = (Source) filesOf(db).get("other", FileSource.class).orElseThrow();
            check(other != raw && "asset.bin".equals(other.lastKey) && other.lastMark == mark, "烘焙应分派给第二个来源");
            check(!mark.isDirty() && !filesOf(db).release("raw") && !filesOf(db).release("other"), "初次登记不置脏且阻止释放");

            raw.change("demo:asset.bin");
            other.change("asset.bin");
            check(callbacks.get() == 1, "多文件共用同一标记时只安排一轮刷新");
            result(db.readFile(FIRST, mark));
            check(mark.isDirty() && !db.markCleanIfCurrent(mark), "只交付部分文件不得确认整组");
            result(db.bakeFile(SECOND, LENGTH, mark));
            check(mark.isDirty() && db.markCleanIfCurrent(mark) && !mark.isDirty(), "烘焙不会自动置净，整组交付后可确认");

            db.unwatchFile(SECOND, mark);
            check("asset.bin".equals(other.lastKey) && other.lastMark == mark, "解除须使用内部键和原标记");
            other.change("asset.bin");
            check(!mark.isDirty() && filesOf(db).release("other"), "单独解除后停止通知并允许释放");
            independentMarks(db, raw, mark);
            failedAndStale(db, raw, mark, callbacks);
            cancelledRead(db, raw, mark);
            lateUnwatch(db, raw, mark);
        }
        System.out.println("DatabaseFileCheck OK");
    }

    private static void independentMarks(DatabaseRegistry db, Source raw, DirtyMarkTransfer mark) throws Exception {
        var another = new DirtyMarkTransfer();
        var old = result(db.readFile(FIRST, another));
        var repeat = result(db.readFile(FIRST, another));
        check(raw.lastMark == another && old.identity() == repeat.identity() && old.stamp().same(repeat.stamp()),
                "同一文件再次读取保留身份、版本和调用方标记");
        raw.change("demo:asset.bin");
        check(mark.isDirty() && another.isDirty(), "同一文件变化要通知两个标记");
        var updated = result(db.readFile(FIRST, another));
        check(updated.identity() == old.identity() && !updated.stamp().same(old.stamp())
                && !Arrays.equals(updated.bytes(), old.bytes()), "文件更新只替换版本和内容，旧快照保持不变");
        check(db.markCleanIfCurrent(another) && !another.isDirty() && mark.isDirty(), "一个标记确认不影响其他标记");
        result(db.readFile(FIRST, mark));
        raw.change("demo:asset.bin");
        check(!db.markCleanIfCurrent(mark) && mark.isDirty() && another.isDirty(), "交付之后、确认之前的变化不能被清掉");
        result(db.readFile(FIRST, another));
        check(db.markCleanIfCurrent(another), "第二个标记可单独刷新");
        db.unwatchFile(FIRST, another);
        result(db.readFile(FIRST, mark));
        check(db.markCleanIfCurrent(mark), "第一个标记仍可确认");
        raw.change("demo:asset.bin");
        check(mark.isDirty() && !another.isDirty(), "解除一个标记不应撤销另一个标记");
        result(db.readFile(FIRST, mark));
        check(db.markCleanIfCurrent(mark), "保留的监听继续有效");
    }

    private static void failedAndStale(DatabaseRegistry db, Source raw, DirtyMarkTransfer mark,
                                       AtomicInteger callbacks) throws Exception {
        int before = callbacks.get();
        result(db.readFile(FIRST, null));
        raw.change("demo:asset.bin");
        check(mark.isDirty(), "不带标记读取不能撤销已有监听");
        raw.gate = CompletableFuture.failedFuture(new IOException("预期的读取失败"));
        reject(db.readFile(FIRST, mark));
        check(!db.markCleanIfCurrent(mark) && mark.isDirty(), "读取失败不能确认，保留脏状态");
        reject(db.bakeFile(FIRST, file -> { throw new IOException("预期的烘焙失败"); }, mark));
        check(!db.markCleanIfCurrent(mark) && mark.isDirty(), "烘焙失败不能确认，保留脏状态");
        var gate = new CompletableFuture<Void>();
        raw.gate = gate;
        var pending = db.readFile(FIRST, mark);
        check(!db.markCleanIfCurrent(mark), "未交付的结果不能确认");
        raw.change("demo:asset.bin");
        gate.complete(null);
        result(pending.handle((value, error) -> null));
        check(callbacks.get() == before + 1, "文件确认后重新通知，刷新中再变更不重复触发");
        check(!db.markCleanIfCurrent(mark) && mark.isDirty(), "读取中再次修改不能被旧结果置净");
        result(db.readFile(FIRST, mark));
        check(mark.isDirty() && db.markCleanIfCurrent(mark) && !mark.isDirty(), "重读成功后由调用方确认");
    }

    private static void cancelledRead(DatabaseRegistry db, Source raw, DirtyMarkTransfer mark) throws Exception {
        raw.change("demo:asset.bin");
        var gate = new CompletableFuture<Void>();
        raw.gate = gate;
        var pending = db.readFile(FIRST, mark).toCompletableFuture();
        check(pending.cancel(false), "允许取消单次等待");
        gate.complete(null);
        check(!db.markCleanIfCurrent(mark) && mark.isDirty(), "取消的读取不算成功交付");
        result(db.readFile(FIRST, mark));
        check(mark.isDirty() && db.markCleanIfCurrent(mark), "取消后可以重试并显式确认");

        var failed = new DirtyMarkTransfer();
        raw.gate = CompletableFuture.failedFuture(new IOException("预期首次读取失败"));
        reject(db.readFile(FIRST, failed));
        raw.change("demo:asset.bin");
        check(!failed.isDirty() && mark.isDirty(), "首次读取失败不新增监听，已有监听仍有效");
        result(db.readFile(FIRST, mark));
        check(db.markCleanIfCurrent(mark), "刷新后可确认原监听");
    }

    private static void lateUnwatch(DatabaseRegistry db, Source raw, DirtyMarkTransfer mark) throws Exception {
        var gate = new CompletableFuture<Void>();
        raw.gate = gate;
        var pending = db.bakeFile(FIRST, LENGTH, mark);
        db.unwatchFile(FIRST, mark);
        check("demo:asset.bin".equals(raw.lastKey) && raw.lastMark == mark, "解除不得改变内部键和标记");
        check(!filesOf(db).release("raw"), "解除监听不能提前释放仍在处理的请求");
        gate.complete(null);
        result(pending.handle((value, error) -> null));
        raw.change("demo:asset.bin");
        check(!mark.isDirty() && filesOf(db).release("raw"), "迟到的结果不能恢复监听");
        int before = created;
        db.unwatchFile(FIRST, mark);
        check(created == before, "重复解除不重建已释放的存储");
    }

    private static <T> T result(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(10, TimeUnit.SECONDS);
    }

    private static void reject(CompletionStage<?> stage) throws Exception {
        try {
            result(stage);
            throw new AssertionError("无效读取应异常完成");
        } catch (ExecutionException expected) {
            check(expected.getCause() != null, "异常应保留原因");
        }
    }

    private static void check(boolean valid, String message) {
        if (!valid) throw new AssertionError(message);
    }
}
