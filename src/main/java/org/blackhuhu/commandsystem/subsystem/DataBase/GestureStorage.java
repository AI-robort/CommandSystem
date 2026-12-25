package org.blackhuhu.commandsystem.subsystem.DataBase;

import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.file.BuildReaderImpl;
import org.blackhuhu.commandsystem.database.file_web.FileWebStorage;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;

/** 同一文件网版本共享不可变规则。签发身份、监听和上一次可用版本由每次申请分别持有。 */
@Version("1.0")
@RegisterDatabase(value = GestureStorage.KEY, side = Side.CLIENT)
public final class GestureStorage implements DataStorage {
    public static final String KEY = "commandsystem:gestures";
    private final Map<BooleanSupplier, GestureRules> compiled = new WeakHashMap<>();
    private BuildReaderImpl files;

    @Override public void init(DataObject shared) {
        files = shared.get(BUILD_READER).orElseThrow().toJava(BuildReaderImpl.class);
    }

    Path localFile(String address) throws IOException { return files.publicFile(address); }

    synchronized GestureRules compile(FileWebHandle file) {
        return compiled.computeIfAbsent(FileWebStorage.revision(file), ignored -> new GestureRules(file.root().data()));
    }

    CompletionStage<DataObject> resolve(GestureSource source, DataObject operation, DirtyMarkTransfer dirty) {
        final GestureRules.Input input;
        try {
            input = GestureRules.Input.parse(operation);
        } catch (IllegalArgumentException invalid) {
            return IssuedHandle.failure("INVALID_KEYS");
        }
        return source.read(this, dirty).thenApply(result -> {
            if (result.error() != null) return IssuedHandle.error(result.error());
            try {
                String key = result.rules().resolve(input);
                return key == null ? IssuedHandle.error("NO_GESTURE")
                        : new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("gesture", key));
            } catch (IllegalArgumentException invalid) {
                return IssuedHandle.error("INVALID_KEYS");
            }
        });
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank() || !type.isInterface()) throw new IllegalArgumentException("需要有效的键和接口");
        for (var contract : required) if (!contract.isInterface()) throw new IllegalArgumentException("需要接口类型");
        return false;
    }

    @Override public synchronized void saveOnRelease() { compiled.clear(); }
}
