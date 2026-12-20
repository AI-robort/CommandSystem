package org.blackhuhu.commandsystem.util.file_reader_write;

import net.neoforged.fml.util.thread.SidedThreadGroups;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.util.infrastructure.file_watch.FileWatchServiceImpl;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** 用临时文件验证按后缀分发和真实监听，测试格式只在当前实例中登记。 */
public final class DataFileReaderCheck {
    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("command-system.files-");
        Path file = dir.resolve("sample.v1.TxT");
        try (var watcher = new FileWatchServiceImpl(SidedThreadGroups.CLIENT)) {
            watcher.start();
            DataFileReader files = new DataFileReaderImpl(watcher);
            DataFileReader.Reader readText = path -> text(Files.readString(path));
            files.registerReader("txt", readText);
            check(field(files.reader(file), "errorCode").equals("FILE_NOT_FOUND"), "文件缺失");
            check(!files.write(file, text("new")) && Files.notExists(file), "只读格式不能创建文件");
            Files.writeString(file, "one");
            check(!files.write(file, text("new")) && Files.readString(file).equals("one"), "只读格式不能覆盖文件");
            check(field(files.reader(file), "text").equals("one"), "多点文件名和混合大小写");
            check(field(files.reader(dir.resolve("none")), "errorCode").equals("NO_READER"), "不能匹配目录的点");

            files.registerWriter("TXT", (path, data) -> Files.writeString(path, field(data, "text")));
            check(files.write(file, text("two")) && field(files.reader(file), "text").equals("two"), "读写独立登记");
            files.registerWriter("out", (path, data) -> { throw new IOException(); });
            check(!files.write(dir.resolve("test.out"), text("x")), "写入失败");
            check(field(files.reader(dir.resolve("test.out")), "errorCode").equals("NO_READER"), "只写格式");
            files.registerReader("bad", path -> { throw new IOException(); });
            check(field(files.reader(dir.resolve("test.bad")), "errorCode").equals("READ_FAILED"), "读取失败");

            var calls = new AtomicInteger();
            var first = new DirtyMarkTransfer(calls::incrementAndGet);
            var second = new DirtyMarkTransfer();
            files.registerReader("txt", path -> {
                DataObject original = readText.read(path);
                Files.writeString(path, "mid");
                return original;
            });
            check(field(files.reader(file, first), "text").equals("two"), "返回读取函数的原始结果");
            await(calls, 1, first);
            files.registerReader("txt", readText);
            files.reader(dir.resolve("./sample.v1.TxT"), first);
            files.reader(file, second);
            Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis() - 5000));
            Thread.sleep(350);
            check(!first.isDirty() && !second.isDirty(), "只有时间戳变化不置脏");
            check(files.write(file, text("six")), "写入等长的新内容");
            await(calls, 2, first, second);
            Files.delete(file);
            await(calls, 3, first, second);
            check(field(files.reader(file), "errorCode").equals("FILE_NOT_FOUND"), "删除后不返回旧数据");
            Files.writeString(file, "new");
            await(calls, 4, first, second);
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(dir);
        }
        System.out.println("DataFileReaderCheck OK");
    }

    private static DataObject text(String value) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("text", value));
    }

    private static String field(DataObject data, String key) {
        return data.get(key).orElseThrow().toJava(String.class);
    }

    private static void await(AtomicInteger calls, int expected, DirtyMarkTransfer... marks) throws InterruptedException {
        long start = System.nanoTime();
        for (DirtyMarkTransfer mark : marks) {
            while (!mark.isDirty() || calls.get() < expected) {
                check(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5), "未通知所有关联标记");
                Thread.sleep(10);
            }
            mark.markClean();
        }
        check(calls.get() == expected, "同一轮重复通知");
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
