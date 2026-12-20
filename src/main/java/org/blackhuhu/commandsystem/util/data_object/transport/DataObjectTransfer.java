package org.blackhuhu.commandsystem.util.data_object.transport;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;

import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.stream.IntStream;

/** 每个连接的每个方向单独创建，所有操作由该连接串行调用。 */
public final class DataObjectTransfer implements org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer {
    private final DataCodecRegistry codec;
    private final Limits limits;
    private final LongSupplier nanoTime;
    private final long timeoutNanos;
    private final LinkedHashMap<UUID, Pending> transfers = new LinkedHashMap<>();
    private long reservedBytes;
    private boolean closed;

    public DataObjectTransfer(DataCodecRegistry codec, Limits limits) {
        this(codec, limits, System::nanoTime);
    }

    DataObjectTransfer(DataCodecRegistry codec, Limits limits, LongSupplier nanoTime) {
        this.codec = Objects.requireNonNull(codec);
        this.limits = Objects.requireNonNull(limits);
        this.nanoTime = Objects.requireNonNull(nanoTime);
        if (limits.partBytes() <= 0 || limits.partsPerObject() <= 0 || limits.inFlight() <= 0
                || limits.bufferedBytes() <= 0 || limits.timeoutMillis() <= 0) {
            throw new IllegalArgumentException("分段传输限额必须为正数");
        }
        timeoutNanos = TimeUnit.MILLISECONDS.toNanos(limits.timeoutMillis());
    }

    @Override
    public Limits limits() {
        return limits;
    }

    @Override
    public Iterable<Part> split(DataObject object) {
        ensureOpen();
        byte[] encoded = codec.objectCodec().encode(object, codec);
        int size = limits.partBytes();
        int count = 1 + (encoded.length - 1) / size;
        if (encoded.length == 0 || encoded.length > codec.limits().objectBytes() || count > limits.partsPerObject()) {
            throw new IllegalArgumentException("对象长度或分段数超限");
        }
        UUID id = UUID.randomUUID();
        // 按需切片，避免为大量分段提前创建数组和对象。
        return () -> IntStream.range(0, count).<Part>mapToObj(index -> {
            int start = index * size;
            int end = start + Math.min(size, encoded.length - start);
            return new org.blackhuhu.commandsystem.util.data_object.transport.Part(id, index, count, encoded.length, Arrays.copyOfRange(encoded, start, end));
        }).iterator();
    }

    @Override
    public Optional<DataObject> accept(Part part) {
        ensureOpen();
        UUID id = part == null ? null : part.transferId();
        if (id == null) {
            throw new IllegalArgumentException("分段缺少传输 ID");
        }
        long now = nanoTime.getAsLong();
        Pending pending = transfers.get(id);
        try {
            int index = part.index();
            int count = part.count();
            int total = part.totalBytes();
            if (index < 0 || index >= count || count > limits.partsPerObject() || total < count
                    || total > codec.limits().objectBytes() || total > (long) count * limits.partBytes()) {
                throw new IllegalArgumentException("非法分段元数据");
            }
            if (pending == null) {
                expire(now);
                // 先预留完整对象的额度，实际存储只随已到达的段增长。
                if (transfers.size() >= limits.inFlight() || total > limits.bufferedBytes() - reservedBytes) {
                    throw new IllegalArgumentException("在途传输数量或字节数超限");
                }
            } else if (pending.count != count || pending.total != total || pending.parts.containsKey(index)
                    || now - pending.started >= timeoutNanos) {
                throw new IllegalArgumentException("分段元数据冲突、重复或已超时");
            }

            byte[] bytes = part.bytes();
            if (bytes == null || bytes.length == 0 || bytes.length > limits.partBytes()) {
                throw new IllegalArgumentException("非法分段长度");
            }
            int remainingParts = count - 1 - (pending == null ? 0 : pending.parts.size());
            int remainingBytes = total - (pending == null ? 0 : pending.received) - bytes.length;
            if (remainingBytes < remainingParts || remainingBytes > (long) remainingParts * limits.partBytes()) {
                throw new IllegalArgumentException("分段长度与声明的对象大小不符");
            }
            if (count == 1) {
                return Optional.of(codec.objectCodec().decode(bytes, codec));
            }
            if (pending == null) {
                pending = new Pending(count, total, now);
                transfers.put(id, pending);
                reservedBytes += total;
            }
            // 本实现的 Part.bytes() 已创建副本。隔离其他 Part 实现可能持有的可变数组。
            pending.parts.put(index, part instanceof org.blackhuhu.commandsystem.util.data_object.transport.Part ? bytes : bytes.clone());
            pending.received += bytes.length;
            if (remainingParts != 0) {
                return Optional.empty();
            }
            discard(id);
            return Optional.of(codec.objectCodec().decode(pending.join(), codec));
        } catch (RuntimeException e) {
            discard(id);
            throw e;
        }
    }

    private static final class Pending {
        final int count;
        final int total;
        final long started;
        final Map<Integer, byte[]> parts = new HashMap<>();
        int received;

        Pending(int count, int total, long started) {
            this.count = count;
            this.total = total;
            this.started = started;
        }

        byte[] join() {
            byte[] result = new byte[total];
            int offset = 0;
            for (int i = 0; i < count; i++) {
                byte[] bytes = parts.remove(i);
                System.arraycopy(bytes, 0, result, offset, bytes.length);
                offset += bytes.length;
            }
            return result;
        }
    }

    private void discard(UUID id) {
        Pending removed = transfers.remove(id);
        if (removed != null) {
            reservedBytes -= removed.total;
        }
    }

    @Override
    public int expire() {
        return expire(nanoTime.getAsLong());
    }

    private int expire(long now) {
        int before = transfers.size();
        // 按第一段到达时间排序，续传不延长寿命。
        while (!transfers.isEmpty() && now - transfers.firstEntry().getValue().started >= timeoutNanos) {
            reservedBytes -= transfers.pollFirstEntry().getValue().total;
        }
        return before - transfers.size();
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("传输连接已关闭");
        }
    }

    @Override
    public void close() {
        closed = true;
        transfers.clear();
        reservedBytes = 0;
    }
}
