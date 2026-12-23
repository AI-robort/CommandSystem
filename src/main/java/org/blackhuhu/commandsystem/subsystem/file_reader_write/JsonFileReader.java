package org.blackhuhu.commandsystem.subsystem.file_reader_write;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.file.RegisterFileCodec;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromMap;

@Version("1.0.0")
@RegisterFileCodec("json")
public final class JsonFileReader implements DataFileReader.ResourceReader {
    @Override
    public DataObject read(Path file) throws IOException {
        var codec = new JsonFileCodec();
        codec.checkSize(file);
        return read(Files.newBufferedReader(file), codec);
    }

    @Override public DataObject readResource(byte[] bytes) throws IOException { return readBytes(bytes); }

    /** 资源包中的清单与磁盘 JSON 使用相同的语法和限制，无需先写入临时目录。 */
    public static DataObject readBytes(byte[] bytes) throws IOException {
        var codec = new JsonFileCodec();
        if (bytes.length > codec.limits.objectBytes()) throw new IOException("JSON 文件过大");
        return read(new InputStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8.newDecoder()), codec);
    }

    private static DataObject read(Reader input, JsonFileCodec codec) throws IOException {
        try (var in = new JsonReader(input)) {
            if (in.peek() != JsonToken.BEGIN_OBJECT) throw new IOException("JSON 根节点必须是对象");
            var fields = readObject(in, 1, codec);
            if (in.peek() != JsonToken.END_DOCUMENT) throw new IOException("JSON 对象后有多余内容");
            return fromMap(DataObjectTypeRegister.shared(), fields);
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            throw new IOException("JSON 内容无效", invalid);
        }
    }

    private static Map<String, Object> readObject(JsonReader in, int depth, JsonFileCodec codec) throws IOException {
        var fields = new LinkedHashMap<String, Object>();
        in.beginObject();
        while (in.hasNext()) {
            String key = in.nextName();
            if (fields.containsKey(key)) throw new IOException("JSON 字段重复 " + key);
            if (fields.size() >= codec.limits.fields()) throw new IOException("JSON 对象字段过多");
            fields.put(key, readValue(in, depth, codec));
        }
        in.endObject();
        return fields;
    }

    private static Object readValue(JsonReader in, int depth, JsonFileCodec codec) throws IOException {
        codec.count(1);
        return switch (in.peek()) {
            case BEGIN_OBJECT -> readObject(in, codec.nextDepth(depth), codec);
            case BEGIN_ARRAY -> {
                int nested = codec.nextDepth(depth);
                var items = new ArrayList<>();
                in.beginArray();
                while (in.hasNext()) items.add(readValue(in, nested, codec));
                in.endArray();
                yield items;
            }
            case STRING -> codec.text(in.nextString());
            case BOOLEAN -> in.nextBoolean();
            case NULL -> { in.nextNull(); yield null; }
            case NUMBER -> {
                String number = in.nextString();
                if (number.indexOf('.') < 0 && number.indexOf('e') < 0 && number.indexOf('E') < 0)
                    yield Long.parseLong(number);
                double value = Double.parseDouble(number);
                if (!Double.isFinite(value)) throw new IOException("JSON 数值超出 Double 范围");
                yield value;
            }
            default -> throw new IOException("JSON 值无效 " + in.getPath());
        };
    }
}
