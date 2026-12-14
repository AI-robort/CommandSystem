package org.blackhuhu.commandsystem.util.data_object;

import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/** 配置文件与包清单使用普通 JSON 对象。保留原始键和字段顺序，按本端协议限额解析。 */
public final class JsonData {
    private JsonData() {}

    public static DataObject parse(String text, DataObjectCodec objects) throws IOException {
        try (var reader = new JsonReader(new StringReader(text))) {
            var fields = new Parser(objects.limits()).object(reader, 1);
            if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException("JSON 对象后有多余内容");
            return objects.fromMap(fields);
        } catch (IllegalStateException | IllegalArgumentException failure) {
            throw new IOException("JSON 对象无效", failure);
        }
    }

    private static final class Parser {
        private final DataObjectCodec.Limits limits;
        private int remaining;

        Parser(DataObjectCodec.Limits limits) {
            this.limits = limits;
            remaining = limits.elements();
        }

        Map<String, Object> object(JsonReader reader, int depth) throws IOException {
            var fields = new LinkedHashMap<String, Object>();
            reader.beginObject();
            while (reader.hasNext()) {
                String name = reader.nextName();
                if (fields.containsKey(name)) throw new IOException("JSON 字段重复 " + reader.getPath());
                if (fields.size() >= limits.fields()) throw new IOException("JSON 字段超限 " + reader.getPath());
                fields.put(name, value(reader, depth + 1));
            }
            reader.endObject();
            return fields;
        }

        Object value(JsonReader reader, int depth) throws IOException {
            if (--remaining < 0 || depth > limits.depth()) throw new IOException("JSON 超限");
            return switch (reader.peek()) {
                case BEGIN_OBJECT -> object(reader, depth);
                case BEGIN_ARRAY -> {
                    var list = new ArrayList<>();
                    reader.beginArray();
                    while (reader.hasNext()) list.add(value(reader, depth + 1));
                    reader.endArray();
                    yield list;
                }
                case STRING -> reader.nextString();
                case BOOLEAN -> reader.nextBoolean();
                case NUMBER -> {
                    String number = reader.nextString();
                    if (number.indexOf('.') < 0 && number.indexOf('e') < 0 && number.indexOf('E') < 0) {
                        yield Long.parseLong(number);
                    }
                    double decimal = Double.parseDouble(number);
                    if (!Double.isFinite(decimal)) throw new IOException("JSON 数字超限");
                    yield decimal;
                }
                case NULL -> { reader.nextNull(); yield null; }
                default -> throw new IOException("JSON 格式无效");
            };
        }
    }
}
