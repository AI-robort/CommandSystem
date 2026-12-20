package org.blackhuhu.commandsystem.api;

import com.google.gson.JsonParser;
import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.file.RegisterFileCodec;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.register_list.FileCodecRegister;
import org.blackhuhu.commandsystem.subsystem.file_reader_write.JsonFileReader;
import org.blackhuhu.commandsystem.subsystem.file_reader_write.JsonFileWriter;
import org.blackhuhu.commandsystem.util.file_reader_write.DataFileReaderImpl;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/** 从 FML 扫描结果装配读写器，覆盖 JSON 往返、失败保护和读写独立选版。 */
public final class JsonFileCodecCheck {
    private static final AtomicInteger readers = new AtomicInteger();
    private static final AtomicInteger writers = new AtomicInteger();

    @Version("1.9")
    @RegisterFileCodec("custom")
    static class OldReader implements DataFileReader.Reader {
        OldReader() { throw new AssertionError("落选读取器不应构造"); }
        @Override public DataObject read(Path file) { throw new AssertionError("落选读取器被调用"); }
    }

    @Version("1.9")
    @RegisterFileCodec("custom")
    static class BaseWriter implements DataFileReader.Writer {
        BaseWriter() { writers.incrementAndGet(); }
        @Override public void write(Path file, DataObject data) throws IOException { Files.writeString(file, "base"); }
    }

    @Version("1.10")
    @RegisterFileCodec("CUSTOM")
    static class NewReader implements DataFileReader.Reader {
        NewReader() { readers.incrementAndGet(); }
        @Override public DataObject read(Path file) { return new org.blackhuhu.commandsystem.util.data_object.DataObject(); }
    }

    @RegisterFileCodec("skip")
    static class MissingVersion extends NewReader {}

    @Version("1.0")
    @RegisterFileCodec("bad")
    static class Both extends NewReader implements DataFileReader.Writer {
        @Override public void write(Path file, DataObject data) { throw new AssertionError(); }
    }

    public static void main(String[] args) throws Exception {
        var rules = RegistryScan.rules();
        check(rules.containsKey(RegisterFileCodec.class.getName()), "缺少文件注册规则");
        RegistryScan.scan(VersionRegistrationCheck.read(JsonFileReader.class, JsonFileWriter.class,
                        OldReader.class, BaseWriter.class, MissingVersion.class),
                Dist.DEDICATED_SERVER, "base", rules);
        RegistryScan.scan(VersionRegistrationCheck.read(NewReader.class), Dist.DEDICATED_SERVER, "addon", rules);
        RegistryScan.registerMembers(rules, Dist.DEDICATED_SERVER);
        try {
            RegistryScan.scan(VersionRegistrationCheck.read(Both.class), Dist.CLIENT, "bad", rules);
            throw new AssertionError("同一注册类不能同时承担读取和写入");
        } catch (RuntimeException expected) {
            if (!(expected.getCause() instanceof IllegalArgumentException)) throw expected;
        }
        DataFileReader files = new DataFileReaderImpl();
        FileCodecRegister.install(files);
        check(readers.get() == 0 && writers.get() == 0, "扫描或装配提前创建读写器");
        Path dir = Files.createTempDirectory("commandsystem-json-");
        Path custom = dir.resolve("test.custom");
        Path file = dir.resolve("test.JsON");
        try {
            check(error(files.reader(dir.resolve("x.skip"))).equals("NO_READER"), "未跳过无版本类");
            try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
                var calls = new ArrayList<java.util.concurrent.Future<DataObject>>();
                for (int i = 0; i < 16; i++) calls.add(pool.submit(() -> files.reader(custom)));
                for (var call : calls) check(call.get().values().isEmpty(), "新版读取应独立胜出");
            }
            check(readers.get() == 1 && writers.get() == 0, "并发首次读取只创建一个读取器");
            DataObject result = files.reader(custom);
            check(files.write(custom, result) && files.write(custom, result) && Files.readString(custom).equals("base")
                    && writers.get() == 1, "新版读取不应覆盖旧版写入，重复写入应复用实例");
            var other = new DataFileReaderImpl();
            FileCodecRegister.install(other);
            check(other.reader(custom).values().isEmpty() && readers.get() == 2 && writers.get() == 1,
                    "不同端的懒加载句柄应相互独立");
            check(error(files.reader(file)).equals("FILE_NOT_FOUND"), "文件缺失错误码");
            check(files.write(file, result) && files.reader(file).values().isEmpty(), "新建空 JSON 对象");
            roundTrip(files, file);
            failedWrite(files, file);
            for (String invalid : List.of("[]", "null", "{}{}", "{", "{\"x\":null,\"x\":1}", "{\"x\":1e999}",
                    "{\"x\":9223372036854775808}", "{\"x\":" + "[".repeat(100) + "0" + "]".repeat(100) + "}")) {
                Files.writeString(file, invalid);
                check(error(files.reader(file)).equals("READ_FAILED"), "非法输入未被拒绝 " + invalid);
            }
        } finally {
            Files.deleteIfExists(custom);
            Files.deleteIfExists(file);
            Files.delete(dir);
        }
        System.out.println("JsonFileCodecCheck OK");
    }

    private static void roundTrip(DataFileReader files, Path file) throws Exception {
        Files.writeString(file, """
                {"标题":"文件","id":9223372036854775807,"ratio":1.25,"none":null,
                 "items":[true,null,{"a.b":[-2,3e2]}]}
                """);
        DataObject data = files.reader(file);
        check(data.get("id").orElseThrow().toJava(Long.class) == Long.MAX_VALUE, "大整数精度");
        check(data.get("ratio").orElseThrow().toJava(Double.class) == 1.25, "小数类型");
        check(data.get("none").orElseThrow().current().isNull(), "显式空值");
        List<?> items = data.get("items").orElseThrow().toJava(List.class);
        check(((ValueContainer) items.get(1)).current().isNull(), "列表空值下标");
        var child = ((ValueContainer) items.get(2)).toJava(DataObject.class);
        child.put("added", 42);
        data.put("raw", List.of(Map.of("flag", false)));
        check(files.write(file, data), "写入普通 JSON");
        var json = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        check(json.get("标题").getAsString().equals("文件") && json.get("id").getAsLong() == Long.MAX_VALUE
                && json.get("none").isJsonNull(), "根对象或精度丢失");
        var array = json.getAsJsonArray("items");
        check(array.get(0).getAsBoolean() && array.get(1).isJsonNull()
                && array.get(2).getAsJsonObject().get("added").getAsInt() == 42
                && array.get(2).getAsJsonObject().getAsJsonArray("a.b").get(1).getAsDouble() == 300,
                "嵌套对象或数组丢失");
        check(!json.getAsJsonArray("raw").get(0).getAsJsonObject().get("flag").getAsBoolean(), "普通 Map 和 List");
        check(files.reader(file).get("items").isPresent(), "读回新文件");
    }

    private static void failedWrite(DataFileReader files, Path file) throws Exception {
        String original = Files.readString(file);
        var cycle = new ArrayList<>();
        cycle.add(cycle);
        for (Object value : List.of(new Object(), List.of(new byte[]{1}), Double.NaN, cycle)) {
            var data = files.reader(file);
            data.put("invalid", value);
            check(!files.write(file, data) && Files.readString(file).equals(original), "写失败破坏原文件");
        }
    }

    private static String error(DataObject data) {
        return data.get("errorCode").orElseThrow().toJava(String.class);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
