package org.blackhuhu.commandsystem.api;

import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;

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

/** 只模拟文件变化和异步交付，实际路由、存储释放及整组确认由数据库处理。 */
public final class DatabaseFileCheck {
    private static final String FIRST = "raw:demo:asset.bin";
    private static final String SECOND = "other:asset.bin";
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

    private record Frame(Stamp stamp) implements FileSource.Snapshot {
        @Override public byte[] bytes() { return new byte[]{1, 2, 3}; }
    }

    private static final class Source extends Plain implements FileSource {
        private final Map<String, Map<DirtyMarkTransfer, Boolean>> listeners = new HashMap<>();
        private CompletableFuture<Void> gate;
        private Frame frame = new Frame(new ProducerStamp());
        private String lastKey;
        private DirtyMarkTransfer lastMark;

        void change(String path) {
            var stamp = new ProducerStamp();
            stamp.now();
            frame = new Frame(stamp);
            listeners.getOrDefault(path, Map.of()).keySet().forEach(DirtyMarkTransfer::markDirty);
        }

        @Override public CompletionStage<Snapshot> readFile(String key, DirtyMarkTransfer dirty) {
            lastKey = key;
            lastMark = dirty;
            if (dirty != null) listeners.computeIfAbsent(key, ignored -> new WeakHashMap<>()).put(dirty, true);
            var captured = frame;
            if (gate == null) return CompletableFuture.completedFuture(captured);
            var pending = gate;
            gate = null;
            return pending.thenApply(ignored -> captured);
        }

        @Override public <T> CompletionStage<T> bakeFile(String key, Cache.Baker<Snapshot, T> baker,
                                                         DirtyMarkTransfer dirty) {
            return readFile(key, dirty).thenCompose(snapshot -> {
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
        try (var db = new DatabaseRegistryImpl()) {
            db.registerDatabaseMethod("plain", () -> Plain.class);
            db.registerDatabaseMethod("raw", () -> Source.class);
            db.registerDatabaseMethod("other", () -> Source.class);
            db.init(DataObjectTypeRegister.builtins().create().builder().build());
            var mark = new DirtyMarkTransfer();
            for (String key : new String[]{"raw", ":x", "raw:", "raw:  ", "unknown:x", "plain:x"}) {
                reject(db.readFile(key, mark));
                reject(db.bakeFile(key, LENGTH, mark));
            }
            db.unwatchFile(FIRST, mark);
            check(created == 0, "无效请求和解除监听不能构造模块");

            var first = result(db.readFile(FIRST, mark));
            check(created == 1, "首次读取只加载实际来源");
            Source raw = (Source) db.get("raw", FileSource.class).orElseThrow();
            check(first.stamp().same(raw.frame.stamp()) && Arrays.equals(first.bytes(), raw.frame.bytes()),
                    "原文读取应交付实际来源的快照");
            check("demo:asset.bin".equals(raw.lastKey) && raw.lastMark == mark, "只切第一个冒号并转交原标记");
            check(result(db.bakeFile(SECOND, LENGTH, mark)) == 3, "应返回调用方指定的烘焙结果");
            Source other = (Source) db.get("other", FileSource.class).orElseThrow();
            check(other != raw && "asset.bin".equals(other.lastKey) && other.lastMark == mark, "烘焙应分派给第二个来源");
            check(!mark.isDirty() && !db.release("raw") && !db.release("other"), "初次登记不置脏且阻止释放");

            raw.change("demo:asset.bin");
            other.change("asset.bin");
            result(db.readFile(FIRST, mark));
            check(mark.isDirty() && !db.markCleanIfCurrent(mark), "只交付部分文件不得确认整组");
            result(db.bakeFile(SECOND, LENGTH, mark));
            check(mark.isDirty() && db.markCleanIfCurrent(mark) && !mark.isDirty(), "烘焙不会自动置净，整组交付后可确认");

            db.unwatchFile(SECOND, mark);
            check("asset.bin".equals(other.lastKey) && other.lastMark == mark, "解除须使用内部键和原标记");
            other.change("asset.bin");
            check(!mark.isDirty() && db.release("other"), "单独解除后停止通知并允许释放");
            failedAndStale(db, raw, mark);
            cancelledRead(db, raw, mark);
            lateUnwatch(db, raw, mark);
        }
        System.out.println("DatabaseFileCheck OK");
    }

    private static void failedAndStale(DatabaseRegistry db, Source raw, DirtyMarkTransfer mark) throws Exception {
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
        check(!db.release("raw"), "解除监听不能提前释放仍在处理的请求");
        gate.complete(null);
        result(pending.handle((value, error) -> null));
        raw.change("demo:asset.bin");
        check(!mark.isDirty() && db.release("raw"), "迟到的结果不能恢复监听");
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
