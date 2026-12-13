package org.blackhuhu.commandsystem.subsystem.database;

import com.google.common.hash.Hashing;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.api.database.FileSource.Snapshot;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;

import java.util.Objects;
import java.util.function.BiFunction;
import java.util.function.Function;

/** 只描述一个处理方法。来源决定实际文件、权限、文件戳和持久指纹。 */
record FileProcessor(String key, boolean bake, boolean preload, boolean persistent,
                     int version, String provider, BiFunction<Module, Snapshot, DataObject> method) {
    FileProcessor {
        Objects.requireNonNull(method);
        Objects.requireNonNull(provider);
        if (version < 1) throw new IllegalArgumentException("无效的文件处理声明 " + key);
    }

    DataObject process(Module instance, Snapshot file) {
        return Objects.requireNonNull(method.apply(instance, file), "文件处理方法返回空引用 " + key);
    }

    /** 内存按同一个烘焙器对象复用，磁盘按处理器、版本及本端协议隔离。 */
    Cache.Baker<Snapshot, DataObject> bind(Function<Snapshot, DataObject> process, DataObject initial, Runnable onMiss) {
        Cache.Baker<Snapshot, DataObject> baker = file -> {
            onMiss.run();
            return process.apply(file);
        };
        if (!persistent) return baker;
        DataObjectCodec codec = DataObjectContents.codecOf(initial).orElse(null);
        if (codec == null) return baker;
        var id = Hashing.sha256().newHasher()
                .putInt(provider.length()).putUnencodedChars(provider)
                .putInt(key.length()).putUnencodedChars(key)
                .putInt(codec.formatVersion()).hash();
        return new Product(baker, new DataType("commandsystem:file/" + id, version), codec);
    }

    private record Product(Cache.Baker<Snapshot, DataObject> method, DataType productType, DataObjectCodec objects)
            implements Cache.PersistentBaker<Snapshot, DataObject>, JavaDataCodec<DataObject> {
        @Override public DataObject bake(Snapshot file) throws Exception { return method.bake(file); }
        @Override public JavaDataCodec<DataObject> codec() { return this; }
        @Override public Class<DataObject> javaType() { return DataObject.class; }
        @Override public byte[] encodeJava(DataObject value) { return objects.encode(value); }
        @Override public DataObject decodeJava(byte[] bytes) { return objects.decode(bytes); }
    }
}
