package org.blackhuhu.commandsystem.subsystem.database.cache;

import com.google.common.hash.Hashing;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache.Artifact;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheRegistry.StoreInfo;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheStore;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheStore.Memo;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType.Definition;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.blackhuhu.commandsystem.util.Side.CLIENT;
import static org.blackhuhu.commandsystem.util.Side.SERVER;

/** 只用临时目录和真实的对象编解码器验证落盘协议；不依赖游戏或运行时注册桥。 */
public final class DiskCacheStoreCheck {
    private static final DataObjectCodec CODEC = DataObjectTypeRegister.builtins().create();
    private static final DataObject INPUTS = CODEC.builder().put("source", "目录/1").put("version", 1).build();
    private static final Definition FORMAT = new Definition("demo:model", 1);
    private static final StoreInfo INFO = new StoreInfo(FORMAT, SERVER, CLIENT, "example", "1.0");
    private static final String ID = "../world/文件:?";

    private static DiskCacheStore store(Path root, StoreInfo info) {
        return new DiskCacheStore(root, info, CODEC, () -> true);
    }

    private static Memo write(ResourceCacheStore store, String id, String text) throws IOException {
        return store.write(id, INPUTS, out -> out.write(text.getBytes(UTF_8)));
    }

    private static String read(ResourceCacheStore store, Artifact artifact) throws IOException {
        try (var stream = store.open(artifact).orElseThrow()) {
            return new String(stream.readAllBytes(), UTF_8);
        }
    }

    private static long count(Path directory) throws IOException {
        try (var paths = Files.list(directory)) { return paths.count(); }
    }

    private static Path object(Path directory, Artifact body) {
        return directory.resolve("objects").resolve(body.sha256().substring(0, 2)).resolve(body.sha256());
    }

    private static void persistence(Path root) throws Exception {
        Path directory = root.resolve("cache/server");
        var live = new AtomicBoolean();
        var first = new DiskCacheStore(directory, INFO, CODEC, live::get);
        reject(IllegalStateException.class, () -> first.lookup(ID));
        live.set(true);
        check(first.lookup(ID).isEmpty() && !Files.exists(directory), "登记和首次查询不写盘");
        var original = write(first, ID, "abc");
        var body = original.artifact();
        check(body.sizeBytes() == 3 && body.sha256().equals(Hashing.sha256().hashBytes("abc".getBytes(UTF_8)).toString()),
                "摘要只计算正文");
        var also = write(first, "second", "abc");
        check(Files.isRegularFile(object(directory, body)) && count(object(directory, body).getParent()) == 1
                        && count(directory.resolve("entries")) == 2,
                "同端共用正文，不共用入口");
        live.set(false);
        reject(IllegalStateException.class, () -> first.open(body));

        var restarted = store(directory, INFO);
        var restored = restarted.lookup(ID).orElseThrow();
        check(restored.inputs().getString("source").equals("目录/1") && read(restarted, restored.artifact()).equals("abc"),
                "重启恢复完整记录");
        check(!restarted.withdraw(original) && !restarted.withdraw(new Memo(ID, restored.inputs(), body)),
                "跨存储和伪造的等值记录不能撤回");
        var same = write(restarted, ID, "abc");
        var again = write(restarted, ID, "abc");
        check(!restarted.withdraw(restored) && !restarted.withdraw(same), "同值重写也应撤销旧记录的撤回权");
        restarted.write(ID, INPUTS.with("version", 2), out -> out.write("abc".getBytes(UTF_8)));
        check(!restarted.withdraw(again) && restarted.lookup(ID).orElseThrow().inputs().getInt("version") == 2,
                "同正文可更新依赖");
        var next = write(restarted, ID, "other");
        check(restarted.withdraw(next) && !restarted.withdraw(next) && restarted.lookup(ID).isEmpty()
                && read(restarted, next.artifact()).equals("other") && read(restarted, body).equals("abc"),
                "撤回不删除已交付的正文");
        check(restarted.lookup("second").orElseThrow().artifact().equals(also.artifact()), "其他入口未受影响");
        for (var other : new StoreInfo[]{
                new StoreInfo(FORMAT, SERVER, CLIENT, "other", "1.0"),
                new StoreInfo(FORMAT, SERVER, CLIENT, "example", "2.0"),
                new StoreInfo(FORMAT, CLIENT, SERVER, "example", "1.0"),
                new StoreInfo(FORMAT, SERVER, SERVER, "example", "1.0")}) {
            var changed = store(directory, other);
            check(changed.lookup("second").isEmpty() && read(changed, body).equals("abc"),
                    "声明隔离索引，同端同格式仍可查重正文");
        }
        var newer = store(directory, new StoreInfo(new Definition(FORMAT.type(), 2), SERVER, CLIENT, "example", "1.0"));
        check(newer.lookup("second").isEmpty(), "格式版本变化不能沿用旧索引");
        reject(IllegalArgumentException.class, () -> newer.open(body));
        check(store(root.resolve("cache/client"), INFO).open(body).isEmpty(), "客户端不能借用内置服正文");
        var other = store(directory, new StoreInfo(FORMAT, SERVER, CLIENT, "other", "1.0"));
        Path index;
        try (var records = Files.list(directory.resolve("entries"))) { index = records.findFirst().orElseThrow(); }
        write(other, "second", "abc");
        Path foreign;
        try (var records = Files.list(directory.resolve("entries"))) {
            foreign = records.filter(path -> !path.equals(index)).findFirst().orElseThrow();
        }
        Files.write(foreign, Files.readAllBytes(index));
        check(other.lookup("second").isEmpty(), "索引正文绑定原声明，替换路径也不能冒用");
        check(restarted.withdraw(restarted.lookup("second").orElseThrow()), "可以撤回重启后从本存储取得的记录");
        check(count(directory.resolve("tmp")) == 0 && !Files.exists(root.resolve("world")), "不透明标识不能影响路径");
    }

    private static void corruption(Path directory) throws Exception {
        var store = store(directory, INFO);
        var original = write(store, ID, "original");
        Artifact body = original.artifact();
        reject(IllegalArgumentException.class, () -> store.lookup(null));
        reject(IllegalArgumentException.class, () -> store.lookup(" "));
        reject(IllegalArgumentException.class, () -> store.open(null));
        reject(IllegalArgumentException.class, () -> store.open(new Artifact(null, body.sha256(), 8)));
        reject(IllegalArgumentException.class, () -> store.open(new Artifact(FORMAT, null, 8)));
        reject(IllegalArgumentException.class, () -> store.open(new Artifact(FORMAT, body.sha256(), -1)));
        reject(IllegalArgumentException.class, () -> store.open(new Artifact(FORMAT, "../file", 1)));
        reject(IllegalArgumentException.class, () -> store.write(ID, null, out -> {}));
        reject(IllegalArgumentException.class, () -> store.write(ID, INPUTS, null));
        reject(IllegalArgumentException.class, () -> store.withdraw(null));
        reject(IllegalArgumentException.class, () -> store.withdraw(new Memo(ID, INPUTS, null)));
        reject(IOException.class, () -> store.open(new Artifact(FORMAT, body.sha256(), DiskCacheStore.MAX_BYTES + 1L)));
        check(store.open(new Artifact(FORMAT, body.sha256(), 7)).isEmpty(), "核对长度");
        try (var stream = store.open(body).orElseThrow()) {
            Files.writeString(object(directory, body), "corrupt!");
            check(store.open(body).isEmpty() && store.lookup(ID).isEmpty(), "等长损坏正文不能命中");
            check(new String(stream.readAllBytes(), UTF_8).equals("original"), "已交付的读取独立于磁盘变化");
        }
        Files.delete(object(directory, body));
        check(store.lookup(ID).isEmpty() && store.open(body).isEmpty(), "正文丢失时旧索引失效");
        var legacy = Hashing.sha256().newHasher().putBytes(ByteBuffer.allocate(4).putInt(1).array())
                .putString("original", UTF_8).hash().toString();
        var prefixed = new Artifact(FORMAT, legacy, 8);
        Files.createDirectories(object(directory, prefixed).getParent());
        Files.writeString(object(directory, prefixed), "original");
        check(store.open(prefixed).isEmpty(), "拒绝旧格式版本前缀的摘要");
        write(store, ID, "original");
        check(read(store, body).equals("original"), "重新写入修复损坏正文");
        Path entry;
        try (var entries = Files.list(directory.resolve("entries"))) { entry = entries.findFirst().orElseThrow(); }
        byte[] bytes = Files.readAllBytes(entry);
        bytes[bytes.length - 33] ^= 1;
        Files.write(entry, bytes);
        check(store.lookup(ID).isEmpty(), "索引校验覆盖输入记录");
        Files.write(entry, new byte[]{1});
        check(store.lookup(ID).isEmpty(), "截断索引不是有效记录");
        write(store, ID, "original");
        reject(IOException.class, () -> store.write(ID, INPUTS, out -> {
            out.write(1);
            throw new IOException("模拟失败");
        }));
        reject(IOException.class, () -> store.write(ID, INPUTS, out -> {
            try { out.write(new byte[DiskCacheStore.MAX_BYTES + 1]); }
            catch (IOException ignored) {}
        }));
        reject(IOException.class, () -> store.write(ID, INPUTS, OutputStream::close));
        reject(IOException.class, () -> store.write(ID, INPUTS, out -> {
            out.write(1);
            out.flush();
            try (var files = Files.list(directory.resolve("tmp"))) {
                Files.write(files.findFirst().orElseThrow(), new byte[]{2});
            }
        }));
        try (var executor = Executors.newSingleThreadExecutor()) {
            reject(IOException.class, () -> store.write(ID, INPUTS, out -> {
                var writer = executor.submit(() -> {
                    try { out.write(1); }
                    catch (IOException ignored) {}
                });
                try { writer.get(10, TimeUnit.SECONDS); }
                catch (Exception failure) { throw new AssertionError(failure); }
            }));
        }
        check(store.lookup(ID).orElseThrow().artifact().equals(body), "失败、篡改和违规使用输出流均保留旧记录");
        var escaped = new AtomicReference<OutputStream>();
        var empty = write(store, "empty", "").artifact();
        check(empty.sizeBytes() == 0 && store.lookup("empty").isPresent() && read(store, empty).isEmpty(), "允许空正文");
        var blocks = write(store, "blocks", "x".repeat(16385));
        check(store.lookup("blocks").orElseThrow().artifact().equals(blocks.artifact()), "多块校验包含最后一字节");
        store.write("escaped", INPUTS, escaped::set);
        reject(IOException.class, () -> escaped.get().write(1));
        check(count(directory.resolve("tmp")) == 0, "失败和成功都清理临时文件");
    }

    private static void racing(Path directory) throws Exception {
        var live = new AtomicBoolean(true);
        var store = new DiskCacheStore(directory, INFO, CODEC, live::get);
        var second = store(directory, new StoreInfo(FORMAT, CLIENT, CLIENT, "other", "2.0"));
        try (var pool = Executors.newFixedThreadPool(6)) {
            for (int round = 0; round < 12; round++) {
                var writes = new ArrayList<Future<Memo>>();
                String body = "shared-" + round;
                var start = new CountDownLatch(1);
                for (int i = 0; i < 24; i++) {
                    String id = "parallel-" + i;
                    var target = i % 2 == 0 ? store : second;
                    writes.add(pool.submit(() -> {
                        start.await();
                        return write(target, id, body);
                    }));
                }
                start.countDown();
                for (int i = 0; i < writes.size(); i++) {
                    var memo = writes.get(i).get(10, TimeUnit.SECONDS);
                    var target = i % 2 == 0 ? store : second;
                    check(target.lookup(memo.id()).orElseThrow().artifact().equals(memo.artifact()), "并发首次写入");
                }
                try (var paths = Files.walk(directory.resolve("objects"))) {
                    check(paths.filter(Files::isRegularFile).count() == round + 1, "并发写入仍按正文去重");
                }
            }
        }
        try (var executor = Executors.newSingleThreadExecutor()) {
            for (String action : new String[]{"replace", "withdraw", "close"}) {
                var previous = write(store, ID, "initial");
                var started = new CountDownLatch(1);
                var resume = new CountDownLatch(1);
                var slow = executor.submit(() -> store.write(ID, INPUTS, out -> {
                    started.countDown();
                    try {
                        if (!resume.await(10, TimeUnit.SECONDS)) throw new IOException("等待超时");
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IOException(interrupted);
                    }
                    out.write(1);
                }));
                try {
                    check(started.await(10, TimeUnit.SECONDS), "写入未启动");
                    check(store.lookup(ID).orElseThrow().artifact().equals(previous.artifact()), "未提交时仍读旧版");
                    switch (action) {
                        case "replace" -> write(store, ID, "new");
                        case "withdraw" -> check(store.withdraw(previous), "当前记录应可撤回");
                        case "close" -> live.set(false);
                    }
                } finally {
                    resume.countDown();
                }
                try {
                    slow.get(10, TimeUnit.SECONDS);
                    throw new AssertionError("迟到写入已提交");
                } catch (ExecutionException failed) {
                    if (!(failed.getCause() instanceof IOException || failed.getCause() instanceof IllegalStateException))
                        throw failed;
                }
                var recorded = store(directory, INFO).lookup(ID);
                if (action.equals("withdraw")) check(recorded.isEmpty(), "迟到任务不能复活已撤回记录");
                else check(read(store(directory, INFO), recorded.orElseThrow().artifact())
                        .equals(action.equals("replace") ? "new" : "initial"), "保留最后一次有效提交");
            }
        }
        check(count(directory.resolve("tmp")) == 0, "取消的任务不遗留临时文件");
    }

    private static void links(Path root) throws Exception {
        Path outside = Files.createDirectory(root.resolve("outside"));
        Path directory = Files.createDirectory(root.resolve("links"));
        try {
            Files.createSymbolicLink(directory.resolve("tmp"), outside);
        } catch (UnsupportedOperationException | java.nio.file.FileSystemException unavailable) {
            System.out.println("Skipping symlink checks (" + unavailable.getClass().getSimpleName() + ")");
            return;
        }
        reject(IOException.class, () -> write(store(directory, INFO), ID, "unsafe"));
        Files.delete(directory.resolve("tmp"));
        var store = store(directory, INFO);
        var artifact = write(store, ID, "safe").artifact();
        Path shard = object(directory, artifact).getParent();
        Files.delete(object(directory, artifact));
        Files.delete(shard);
        Files.createSymbolicLink(shard, outside);
        reject(IOException.class, () -> store.open(artifact));
        reject(IOException.class, () -> write(store, ID, "safe"));
        Path bad = Files.createDirectory(root.resolve("bad-index"));
        Files.createSymbolicLink(bad.resolve("entries"), outside);
        reject(IOException.class, () -> store(bad, INFO).lookup(ID));
        reject(IOException.class, () -> write(store(bad, INFO), ID, "unsafe"));
        check(count(outside) == 0, "拒绝链接指向的临时、索引和正文目录");
    }

    @FunctionalInterface private interface Operation { void run() throws Exception; }

    private static void reject(Class<? extends Throwable> type, Operation action) throws Exception {
        try { action.run(); }
        catch (Exception expected) {
            if (!type.isInstance(expected)) throw expected;
            return;
        }
        throw new AssertionError("预期失败 " + type.getSimpleName());
    }

    private static void check(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("disk-cache-");
        try {
            persistence(root);
            corruption(root.resolve("corrupt"));
            racing(root.resolve("race"));
            links(root);
            System.out.println("DiskCacheStoreCheck passed");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
}
