package org.blackhuhu.commandsystem.subsystem.database.cache;

import com.google.common.hash.Hashing;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Objects;

/** 成品文件只保存通过校验的编码数据。文件名包含输入指纹，旧任务不会替换不同版本。 */
record ProductFile<T>(Path path, JavaDataCodec<T> codec) {
    private static final int CHECKSUM_BYTES = 32;

    static <S, T> ProductFile<T> forRequest(Path directory, Cache.Source<S> source, Stamp stamp,
                                            Cache.Baker<S, T> baker) {
        if (!(source instanceof Cache.PersistentSource<S> persistent)
                || !(baker instanceof Cache.PersistentBaker<S, T> recipe)) return null;
        try {
            String key = persistent.key();
            String fingerprint = persistent.fingerprint(stamp);
            DataType type = recipe.productType();
            int separator = key.indexOf(':');
            if (separator < 1 || key.substring(0, separator).isBlank() || key.substring(separator + 1).isBlank()
                    || fingerprint.isBlank() || type.id().isBlank() || type.version() <= 0) return null;
            // 固定编码和长度分隔，任何资源键都不能改变缓存文件的目录。
            String id = Hashing.sha256().newHasher()
                    .putInt(key.length()).putUnencodedChars(key)
                    .putInt(fingerprint.length()).putUnencodedChars(fingerprint)
                    .putInt(type.id().length()).putUnencodedChars(type.id())
                    .putInt(type.version()).hash().toString();
            return new ProductFile<>(directory.resolve(id + ".bake"), Objects.requireNonNull(recipe.codec()));
        } catch (IOException unavailable) {
            // 无法获取跨启动指纹时仍可按本次运行的版本戳烘焙。
            return null;
        }
    }

    T read() {
        try {
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null;
            try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                byte[] expected = input.readNBytes(CHECKSUM_BYTES);
                byte[] bytes = input.readAllBytes();
                if (!MessageDigest.isEqual(expected, checksum(bytes))) return null;
                return codec.javaType().cast(codec.decodeJava(bytes));
            }
        } catch (IOException | RuntimeException unusable) {
            // 包括截断、校验失败和格式不兼容。后续仅用完整的新产物替换。
            return null;
        }
    }

    void save(T product, Validation validation) {
        try {
            byte[] bytes = codec.encodeJava(product);
            Path directory = Files.createDirectories(path.getParent());
            Path temporary = Files.createTempFile(directory, "bake-", ".tmp");
            try {
                try (var output = Files.newOutputStream(temporary)) {
                    output.write(checksum(bytes));
                    output.write(bytes);
                }
                validation.check();
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException | RuntimeException unavailable) {
            // 编码或原子替换失败时仅保留内存结果。调用方还会在交付前复核版本和授权。
        }
    }

    private byte[] checksum(byte[] bytes) {
        return Hashing.sha256().newHasher().putUnencodedChars(path.getFileName().toString())
                .putBytes(bytes).hash().asBytes();
    }

    @FunctionalInterface
    interface Validation {
        void check() throws IOException;
    }
}
