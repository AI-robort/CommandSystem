package org.blackhuhu.commandsystem.subsystem.DataBase;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.stream.Collectors;

/** GuiVM 的本地手势表。初值为组合键到手势键的映射，鼠标和操作帧仍由 GuiVM 处理。 */
@Version("1.0")
@RegisterDatabase(value = GestureStorage.KEY, side = Side.CLIENT)
public final class GestureStorage implements DataStorage {
    public static final String KEY = "commandsystem:gestures";
    private record Gestures(Map<String, String> entries) {}

    @Override public void update(DataNode node, DataObject data) {
        var next = new HashMap<String, String>();
        data.values().forEach((keys, gesture) -> {
            if (next.putIfAbsent(normalize(keys), gesture.toJava(String.class)) != null)
                throw new IllegalArgumentException("手势键重复 " + keys);
        });
        node.putLocal(KEY, new Gestures(Map.copyOf(next)));
    }

    private static String normalize(String keys) {
        return Arrays.stream(keys.toLowerCase(Locale.ROOT).split("\\+", -1)).map(String::strip)
                .peek(key -> {
                    if (key.isEmpty()) throw new IllegalArgumentException("组合键含空键");
                }).distinct().sorted().collect(Collectors.joining("+"));
    }

    public CompletionStage<DataObject> resolve(DataNode node, DataObject input) {
        try {
            String keys = input == null ? null : input.get("keys").map(field -> field.toJava(String.class)).orElse(null);
            var gestures = node.local(KEY).orElseThrow().toJava(Gestures.class).entries();
            var gesture = keys == null ? null : gestures.get(normalize(keys));
            return CompletableFuture.completedFuture(gesture == null ? IssuedHandle.error("NO_GESTURE")
                    : new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("gesture", gesture)));
        } catch (IllegalArgumentException invalid) {
            return CompletableFuture.completedFuture(IssuedHandle.error("INVALID_KEYS"));
        }
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank() || !type.isInterface() || Arrays.stream(required).anyMatch(c -> !c.isInterface()))
            throw new IllegalArgumentException("需要非空键和接口");
        return false;
    }
}
