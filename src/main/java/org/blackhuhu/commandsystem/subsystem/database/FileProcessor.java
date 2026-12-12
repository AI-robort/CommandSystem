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
import java.util.regex.Pattern;

/** 只描述一个处理方法。来源决定实际文件、权限、文件戳和持久指纹。 */
record FileProcessor(String key, Pattern pattern, boolean bake, boolean preload, boolean persistent,
                     int version, String provider, BiFunction<Module, Snapshot, DataObject> method) {
    FileProcessor {
        Objects.requireNonNull(method);
        Objects.requireNonNull(provider);
        if (pattern.pattern().isBlank() || version < 1) throw new IllegalArgumentException("无效的文件处理声明 " + key);
    }

    String path(DataObject args) {
        if (args.values().size() != 1 || !args.values().containsKey("path")) {
            throw new IllegalArgumentException("文件处理方法仅接受 path 参数 " + key);
        }
        String path = args.getString("path");
        if (!matches(path)) throw new IllegalArgumentException("文件不在处理范围内 " + key + " / " + path);
        return path;
    }

    /** 只接受规范内部键，不把未校验的路径交给正则。真实包根和符号链接仍由来源检查。 */
    boolean matches(String path) {
        if (path == null || path.isBlank() || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0) return false;
        for (String part : path.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) return false;
        }
        return pattern.matcher(path).matches();
    }

    DataObject process(Module instance, Snapshot file) {
        return Objects.requireNonNull(method.apply(instance, file), "文件处理方法返回空引用 " + key);
    }

    /** 内存按同一个烘焙器对象复用，磁盘按处理器、版本及本端协议隔离。 */
    Cache.Baker<Snapshot, DataObject> bind(Module instance, DataObject initial, Runnable onMiss) {
        Cache.Baker<Snapshot, DataObject> baker = file -> {
            onMiss.run();
            return process(instance, file);
        };
        if (!persistent) return baker;
        DataObjectCodec codec = DataObjectContents.codecOf(initial).orElse(null);
        if (codec == null) return baker;
        String regex = pattern.pattern();
        var id = Hashing.sha256().newHasher()
                .putInt(provider.length()).putUnencodedChars(provider)
                .putInt(key.length()).putUnencodedChars(key)
                .putInt(regex.length()).putUnencodedChars(regex)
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
