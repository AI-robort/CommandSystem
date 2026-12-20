package org.blackhuhu.commandsystem.subsystem.file_reader_write;

import com.google.common.base.Utf8;
import com.google.gson.stream.JsonWriter;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.file.RegisterFileCodec;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

@Version("1.0.0")
@RegisterFileCodec("json")
public final class JsonFileWriter implements DataFileReader.Writer {
    @Override
    public void write(Path file, DataObject data) throws IOException {
        Objects.requireNonNull(data);
        var codec = new JsonFileCodec();
        Path target = file.toAbsolutePath();
        Path temp = Files.createTempFile(target.getParent(), ".commandsystem-", ".tmp");
        try {
            try (var out = new JsonWriter(Files.newBufferedWriter(temp))) {
                out.setIndent("  ");
                out.setSerializeNulls(true);
                writeValue(out, data, 0, codec);
            }
            codec.checkSize(temp);
            try {
                Files.move(temp, target, ATOMIC_MOVE, REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temp, target, REPLACE_EXISTING);
            }
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            throw new IOException("数据无法写为 JSON", invalid);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private static void writeValue(JsonWriter out, Object value, int depth, JsonFileCodec codec) throws IOException {
        if (value instanceof ValueContainer field) {
            if (field.current().isNull()) {
                out.nullValue();
                return;
            }
            value = field.toJava(Object.class);
            if (value == null) throw new IOException("字段缺少 Java 转换器");
        }
        if (value instanceof DataObject object) value = object.values();
        switch (value) {
            case null -> out.nullValue();
            case Boolean flag -> out.value(flag);
            case String string -> out.value(codec.text(string));
            case Number n when n instanceof Long || n instanceof Integer || n instanceof Byte
                    || n instanceof Short || n instanceof Double || n instanceof Float -> out.value(n);
            case List<?> items -> {
                int nested = codec.nextDepth(depth);
                codec.count(items.size());
                out.beginArray();
                for (var item : items) writeValue(out, item, nested, codec);
                out.endArray();
            }
            case Map<?, ?> fields -> {
                int nested = codec.nextDepth(depth);
                if (fields.size() > codec.limits.fields()) throw new IOException("JSON 字段过多");
                codec.count(fields.size());
                out.beginObject();
                for (var entry : fields.entrySet()) {
                    if (!(entry.getKey() instanceof String key) || key.isEmpty() || Utf8.encodedLength(key) > codec.limits.keyBytes())
                        throw new IOException("无效的 JSON 字段名");
                    out.name(key);
                    writeValue(out, entry.getValue(), nested, codec);
                }
                out.endObject();
            }
            default -> throw new IOException("JSON 不支持 " + value.getClass().getName());
        }
    }
}
