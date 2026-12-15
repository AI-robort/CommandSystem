package org.blackhuhu.commandsystem.auto_register.command_system;

import com.google.common.hash.Hashing;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.RegistrationPath;
import org.blackhuhu.commandsystem.api.database.command_system.CacheFiles;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.database.command_system.FileRegistration;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.List;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** 只处理成品字节。成品身份、格式和过期判断仍归通用缓存。 */
@Version("1.0.0")
@RegisterFileMethod(parent = CommandSystemFiles.KEY, key = CacheFiles.KEY, side = Side.COMMON)
public final class CacheFilesImpl implements CacheFiles {
    public static final class Layout implements FileRegistration {
        @Override public RegistrationPath directory(RegistrationPath parent) { return ROOT; }
    }

    public static final RegistrationPath ROOT = new RegistrationPath(null, KEY) {
        @Override public List<RegistrationPath> directories() { return List.of(LOCAL, CLIENT, SERVER); }
    };
    public static final RegistrationPath LOCAL = new RegistrationPath(ROOT, "local");
    public static final RegistrationPath CLIENT = new RegistrationPath(ROOT, "client");
    public static final RegistrationPath SERVER = new RegistrationPath(ROOT, "server");

    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
    private Path directory;

    public CacheFilesImpl() {}
    public CacheFilesImpl(Path directory) { this.directory = directory.toAbsolutePath().normalize(); }

    @Override public void init(DataObject data) {
        directory = data.get("directory", Path.class).toAbsolutePath().normalize();
    }

    private Path file(String id) {
        if (!DIGEST.matcher(id).matches()) throw new IllegalArgumentException("非法缓存摘要");
        return directory.resolve(id + ".bake");
    }

    private static byte[] checksum(Path path, byte[] bytes) {
        return Hashing.sha256().newHasher().putUnencodedChars(path.getFileName().toString()).putBytes(bytes).hash().asBytes();
    }

    @Override public Optional<byte[]> read(String id) throws IOException {
        Path file = file(id);
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
        DatabasePaths.requireDirectory(directory);
        try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] digest = in.readNBytes(32);
            byte[] bytes = in.readAllBytes();
            return MessageDigest.isEqual(digest, checksum(file, bytes)) ? Optional.of(bytes) : Optional.empty();
        }
    }

    @Override public void write(String id, byte[] content, BooleanSupplier current) throws IOException {
        Path target = file(id);
        if (!current.getAsBoolean()) return;
        Files.createDirectories(directory);
        DatabasePaths.requireDirectory(directory);
        Path temporary = Files.createTempFile(directory, "bake-", ".tmp");
        try {
            try (var out = Files.newOutputStream(temporary)) {
                out.write(checksum(target, content));
                out.write(content);
            }
            if (current.getAsBoolean()) {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... also) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... also) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
    @Override public void saveOnRelease() {}
}
