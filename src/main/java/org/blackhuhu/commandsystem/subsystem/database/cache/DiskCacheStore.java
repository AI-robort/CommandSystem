package org.blackhuhu.commandsystem.subsystem.database.cache;

import com.google.common.collect.MapMaker;
import com.google.common.hash.HashCode;
import com.google.common.hash.Hashing;
import com.google.common.hash.HashingOutputStream;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache.Artifact;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheRegistry.StoreInfo;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheStore;
import org.blackhuhu.commandsystem.subsystem.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.util.Side;

import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.WRITE;

/** 同端共用不可变正文。只有入口索引参与替换、撤回和声明选版。 */
public final class DiskCacheStore implements ResourceCacheStore {
    public static final int MAX_BYTES = 16 << 20;
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    private static final int MAGIC = 0x43534301;
    // 文件头、一次提交的随机标识、正文长度与摘要、编码的 inputs、绑定入口键的校验和。
    private static final int OVERHEAD = Integer.BYTES + 16 + Long.BYTES + 32 + 32;
    private final Path root;
    private final Path entries;
    private final Path objects;
    private final Path tmp;
    private final StoreInfo info;
    private final DataObjectCodec codec;
    private final BooleanSupplier active;
    // 同值重写也产生新的提交。按对象身份弱引用，不能拿别的存储返回的等值记录撤回。
    private final Map<Memo, HashCode> issued = new MapMaker().weakKeys().makeMap();

    public DiskCacheStore(Path directory, StoreInfo info, DataObjectCodec codec, BooleanSupplier active) {
        if (directory == null || codec == null || active == null || info == null || info.definition() == null
                || blank(info.definition().type()) || info.definition().formatVersion() <= 0
                || info.from() == null || info.from() == Side.COMMON || info.to() == null || info.to() == Side.COMMON
                || blank(info.provider()) || blank(info.implementationVersion())) {
            throw new IllegalArgumentException("缓存存储声明无效");
        }
        this.root = directory.toAbsolutePath().normalize();
        this.entries = root.resolve("entries");
        this.objects = root.resolve("objects");
        this.tmp = root.resolve("tmp");
        this.info = info;
        this.codec = codec;
        this.active = active;
    }

    private static boolean blank(String text) { return text == null || text.isBlank(); }

    private void checkActive() {
        if (!active.getAsBoolean()) throw new IllegalStateException("缓存尚未冻结或已经关闭");
    }

    private HashCode key(String id) {
        if (blank(id)) throw new IllegalArgumentException("缓存入口标识为空");
        var hash = Hashing.sha256().newHasher().putInt(MAGIC).putInt(codec.formatVersion())
                .putInt(info.definition().formatVersion());
        for (String part : new String[]{info.definition().type(), info.from().name(), info.to().name(),
                info.provider(), info.implementationVersion(), id}) {
            hash.putInt(part.length()).putUnencodedChars(part);
        }
        return hash.hash();
    }

    private static HashCode checksum(HashCode key, byte[] bytes) {
        return Hashing.sha256().newHasher().putBytes(key.asBytes()).putBytes(bytes, 0, bytes.length - 32).hash();
    }

    private Memo issue(Memo memo, HashCode stamp) {
        issued.put(memo, stamp);
        return memo;
    }

    private record Index(byte[] data, HashCode stamp) {}

    private Index readIndex(HashCode key) throws IOException {
        var path = entries.resolve(key.toString());
        byte[] data = withPath(path, () -> read(path, (long) codec.limits().objectBytes() + OVERHEAD));
        if (data == null || data.length < OVERHEAD) return null;
        var stamp = checksum(key, data);
        if (!Arrays.equals(data, data.length - 32, data.length, stamp.asBytes(), 0, 32)) return null;
        return new Index(data, stamp);
    }

    @Override public Optional<Memo> lookup(String id) throws IOException {
        checkActive();
        var record = readIndex(key(id));
        if (record == null) return Optional.empty();
        byte[] data = record.data;
        var index = ByteBuffer.wrap(data);
        if (index.getInt() != MAGIC) return Optional.empty();
        index.position(Integer.BYTES + 16);
        long size = index.getLong();
        if (size < 0 || size > MAX_BYTES) return Optional.empty();
        byte[] digest = new byte[32];
        index.get(digest);
        var artifact = new Artifact(info.definition(), HashCode.fromBytes(digest).toString(), size);
        DataObject inputs;
        try {
            inputs = codec.decode(Arrays.copyOfRange(data, index.position(), data.length - 32));
        } catch (IllegalArgumentException corrupt) {
            return Optional.empty();
        }
        var path = objectPath(artifact);
        if (!withPath(path, () -> matches(path, artifact))) return Optional.empty();
        checkActive();
        return Optional.of(issue(new Memo(id, inputs, artifact), record.stamp));
    }

    @Override public Optional<InputStream> open(Artifact artifact) throws IOException {
        checkActive();
        if (artifact == null || !info.definition().equals(artifact.format()) || artifact.sizeBytes() < 0
                || artifact.sha256() == null || !SHA256.matcher(artifact.sha256()).matches()) {
            throw new IllegalArgumentException("缓存成品格式或引用无效");
        }
        if (artifact.sizeBytes() > MAX_BYTES) throw new IOException("缓存成品超限");
        var path = objectPath(artifact);
        var bytes = withPath(path, () -> read(path, artifact.sizeBytes()));
        if (bytes == null || bytes.length != artifact.sizeBytes()
                || !Hashing.sha256().hashBytes(bytes).toString().equals(artifact.sha256())) return Optional.empty();
        checkActive();
        return Optional.of(new ByteArrayInputStream(bytes));
    }

    private Path objectPath(Artifact artifact) {
        String hash = artifact.sha256();
        return objects.resolve(hash.substring(0, 2)).resolve(hash);
    }

    /** 定时复核和写入去重只需摘要，避免为每次查询分配一份完整正文。 */
    private boolean matches(Path path, Artifact artifact) throws IOException {
        try (var file = CommandSystemFiles.openCache(root, path)) {
            long remaining = artifact.sizeBytes();
            if (file == null || file.size() != remaining) return false;
            var hash = Hashing.sha256().newHasher();
            var block = ByteBuffer.allocate((int) Math.min(8192, remaining));
            while (remaining > 0) {
                int count = file.read(block);
                if (count < 0) return false;
                hash.putBytes(block.flip());
                block.clear();
                remaining -= count;
            }
            return remaining == 0 && file.size() == artifact.sizeBytes() && hash.hash().toString().equals(artifact.sha256());
        }
    }

    @Override public Memo write(String id, DataObject inputs, Output output) throws IOException {
        checkActive();
        HashCode key = key(id);
        if (inputs == null || output == null) throw new IllegalArgumentException("缓存输入或输出为空");
        Path entry = entries.resolve(key.toString());
        try (var ticket = Ticket.begin(entry)) {
            byte[] encoded;
            try {
                encoded = codec.encode(inputs);
            } catch (IllegalArgumentException failure) {
                throw new IOException("缓存依赖记录编码失败", failure);
            }
            directory(tmp, true);
            Path file = Files.createTempFile(tmp, "object-", ".tmp");
            try {
                Artifact artifact = bake(file, output);
                checkActive();
                var memo = new Memo(id, inputs, artifact);
                return withPath(objectPath(artifact), () -> commit(ticket, key, memo, encoded, file));
            } finally {
                if (directory(tmp, false)) Files.deleteIfExists(file);
            }
        }
    }

    private Artifact bake(Path file, Output output) throws IOException {
        try (var sink = new HashingOutputStream(Hashing.sha256(),
                new BufferedOutputStream(Files.newOutputStream(file, WRITE, NOFOLLOW_LINKS)))) {
            var out = new LimitedOutput(sink);
            try {
                output.write(out);
            } finally {
                out.finished = true;
            }
            if (out.failure != null) throw out.failure;
            sink.flush();
            return new Artifact(info.definition(), sink.hash().toString(), out.length);
        }
    }

    private Memo commit(Ticket ticket, HashCode key, Memo memo, byte[] encoded, Path staged) throws IOException {
        var artifact = memo.artifact();
        Path target = objectPath(artifact);
        boolean publish = !matches(target, artifact);
        // 成品去重时沿用已经复核的正文。首次写入或修复损坏文件时，复核暂存文件的实际字节。
        if (publish && !matches(staged, artifact)) throw new IOException("缓存正文校验失败");
        directory(target.getParent(), true);
        directory(entries, true);
        if (!directory(tmp, false)) throw new IOException("缓存临时目录丢失");
        var nonce = UUID.randomUUID();
        var index = ByteBuffer.allocate(OVERHEAD + encoded.length);
        index.putInt(MAGIC).putLong(nonce.getMostSignificantBits()).putLong(nonce.getLeastSignificantBits())
                .putLong(artifact.sizeBytes()).put(HashCode.fromString(artifact.sha256()).asBytes())
                .put(encoded);
        HashCode stamp = checksum(key, index.array());
        index.put(stamp.asBytes());
        Path file = Files.createTempFile(tmp, "entry-", ".tmp");
        try {
            Files.write(file, index.array(), WRITE, NOFOLLOW_LINKS);
            synchronized (ticket.order) {
                if (ticket.stale()) throw new IOException("缓存提交已被更新的任务取代");
                if (!directory(tmp, false) || !directory(entries, false) || !directory(target.getParent(), false)
                        || !Files.isRegularFile(file, NOFOLLOW_LINKS) || !Files.isRegularFile(staged, NOFOLLOW_LINKS)
                        || Files.isSymbolicLink(ticket.entry) || Files.isSymbolicLink(target)) {
                    throw new IOException("缓存提交路径无效");
                }
                // 与注册表关闭共用提交锁。烘焙、读盘、摘要校验都在锁外。
                synchronized (active) {
                    checkActive();
                    if (publish) Files.move(staged, target, ATOMIC_MOVE, REPLACE_EXISTING);
                    Files.move(file, ticket.entry, ATOMIC_MOVE, REPLACE_EXISTING);
                }
                ticket.order.latest = ticket.number;
            }
            return issue(memo, stamp);
        } finally {
            if (directory(tmp, false)) Files.deleteIfExists(file);
        }
    }

    @Override public boolean withdraw(Memo expected) throws IOException {
        checkActive();
        if (expected == null || blank(expected.id()) || expected.inputs() == null || expected.artifact() == null) {
            throw new IllegalArgumentException("预期记录不完整");
        }
        HashCode stamp = issued.get(expected);
        if (stamp == null) return false;
        HashCode key = key(expected.id());
        try (var ticket = Ticket.begin(entries.resolve(key.toString()))) {
            synchronized (ticket.order) {
                if (ticket.stale()) return false;
                var index = readIndex(key);
                if (index == null || !index.stamp.equals(stamp)) return false;
                synchronized (active) {
                    checkActive();
                    if (!Files.deleteIfExists(ticket.entry)) return false;
                }
                ticket.order.latest = ticket.number;
                return true;
            }
        }
    }

    /** 目录逐层创建。创建子目录前先验证父级，避免沿符号链接写到缓存根以外。 */
    private static boolean directory(Path path, boolean create) throws IOException {
        try {
            if (Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS).isDirectory()
                    && path.equals(path.toRealPath())) return true;
            throw new IOException("缓存目录不安全 " + path);
        } catch (NoSuchFileException missing) {
            if (!create) return false;
            if (path.getParent() == null) throw missing;
            directory(path.getParent(), true);
            try {
                Files.createDirectory(path);
            } catch (FileAlreadyExistsException concurrent) {
                // 其他存储同时首次写入同一端，仍需检查实际创建的目录。
            }
            if (!directory(path, false)) throw missing;
            return true;
        }
    }

    /** 用同一文件句柄取长度和字节。返回独立快照，替换索引不影响已经交付的流。 */
    private byte[] read(Path path, long limit) throws IOException {
        try (var file = CommandSystemFiles.openCache(root, path)) {
            if (file == null) return null;
            long size = file.size();
            if (size > limit || size > Integer.MAX_VALUE) return null;
            var bytes = ByteBuffer.allocate((int) size);
            while (bytes.hasRemaining()) if (file.read(bytes) < 0) return null;
            return file.size() == size ? bytes.array() : null;
        }
    }

    @FunctionalInterface
    private interface FileAccess<T> {
        T run() throws IOException;
    }

    /**
     * 多个入口可能同时首次写入相同正文。检查、去重和替换共用正文路径锁，避免 Windows
     * 在另一线程校验已打开的目标时拒绝替换。提交先锁正文再锁索引，查询读取索引后即释放。
     */
    private static <T> T withPath(Path path, FileAccess<T> access) throws IOException {
        try (var ticket = Ticket.begin(path)) {
            synchronized (ticket.order) { return access.run(); }
        }
    }

    /** 只协调同路径的并发访问，最后一个任务返回即释放，不记录任何运行时实例。 */
    private static final class Order {
        long issued;
        long latest;
        int users;
    }

    private record Ticket(Path entry, Order order, long number) implements AutoCloseable {
        private static final Map<Path, Order> WRITING = new HashMap<>();

        static Ticket begin(Path entry) {
            synchronized (WRITING) {
                var order = WRITING.computeIfAbsent(entry, ignored -> new Order());
                order.users++;
                return new Ticket(entry, order, ++order.issued);
            }
        }

        boolean stale() { return number < order.latest; }

        @Override public void close() {
            synchronized (WRITING) {
                if (--order.users == 0) WRITING.remove(entry);
            }
        }
    }

    private static final class LimitedOutput extends OutputStream {
        private final Thread owner = Thread.currentThread();
        private final OutputStream sink;
        private int length;
        private volatile boolean finished;
        private volatile IOException failure;

        LimitedOutput(OutputStream sink) { this.sink = sink; }

        private void check(int amount) throws IOException {
            if (failure != null) throw failure;
            if (finished || owner != Thread.currentThread()) throw failure = new IOException("缓存输出流不在本次回调内");
            if (amount > MAX_BYTES - length) throw failure = new IOException("缓存成品超限");
        }

        @Override public void write(int b) throws IOException {
            check(1);
            try { sink.write(b); length++; }
            catch (IOException error) { throw failure = error; }
        }

        @Override public void write(byte[] bytes, int offset, int count) throws IOException {
            check(count);
            try { sink.write(bytes, offset, count); length += count; }
            catch (IOException error) { throw failure = error; }
        }

        @Override public void flush() throws IOException {
            check(0);
            try { sink.flush(); }
            catch (IOException error) { throw failure = error; }
        }

        @Override public void close() throws IOException {
            throw failure = new IOException("缓存输出流只能由存储关闭");
        }
    }
}
