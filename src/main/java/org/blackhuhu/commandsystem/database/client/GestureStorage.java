package org.blackhuhu.commandsystem.database.client;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.database.handle.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.registry.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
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
    private volatile Map<String, String> gestures = Map.of();

    @RegisterDataHandle(KEY)
    public static DataHandle issue(DataTable table, String key, DataObject request) {
        var target = table.bridges(KEY, GestureStorage.class);
        return table.handle(Map.of("resolve", target.wrap(GestureStorage::resolve, () -> true)));
    }

    @Override public void init(DataObject data) {
        var next = new HashMap<String, String>();
        data.values().forEach((keys, gesture) -> {
            if (next.putIfAbsent(normalize(keys), gesture.toJava(String.class)) != null)
                throw new IllegalArgumentException("手势键重复 " + keys);
        });
        gestures = Map.copyOf(next);
    }

    private static String normalize(String keys) {
        return Arrays.stream(keys.toLowerCase(Locale.ROOT).split("\\+", -1)).map(String::strip)
                .peek(key -> {
                    if (key.isEmpty()) throw new IllegalArgumentException("组合键含空键");
                }).distinct().sorted().collect(Collectors.joining("+"));
    }

    public CompletionStage<DataObject> resolve(DataObject input) {
        try {
            String keys = input == null ? null : input.get("keys").map(field -> field.toJava(String.class)).orElse(null);
            var gesture = keys == null ? null : gestures.get(normalize(keys));
            return CompletableFuture.completedFuture(gesture == null ? IssuedHandle.error("NO_GESTURE")
                    : new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("gesture", gesture)));
        } catch (IllegalArgumentException invalid) {
            return CompletableFuture.completedFuture(IssuedHandle.error("INVALID_KEYS"));
        }
    }

    @Override public void saveOnRelease() {}
    @Override public boolean release(String key) { return false; }
    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank() || !type.isInterface() || Arrays.stream(required).anyMatch(c -> !c.isInterface()))
            throw new IllegalArgumentException("需要非空键和接口");
        return false;
    }
}
