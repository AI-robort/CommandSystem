package org.blackhuhu.commandsystem.network.database;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.database.network.DatabaseChannel;
import org.blackhuhu.commandsystem.network.ObjectParts;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.data_object.transport.DataObjectTransfer;

import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/** 一个连接一份重组状态。只信任连接提供的身份，包内没有账号或系统入口字段。 */
public abstract class DatabaseConnection implements DatabaseChannel {
    private static final System.Logger LOG = System.getLogger(DatabaseConnection.class.getName());
    private final DataObjectTransfer packets;
    private final Consumer<Part> output;
    protected volatile boolean closed;
    protected volatile long epoch;

    protected DatabaseConnection(Consumer<Part> output) {
        var codec = DataObjectTypeRegister.shared();
        packets = new DataObjectTransfer(codec, ObjectParts.limits(codec));
        this.output = output;
    }

    protected abstract void accept(String kind, long generation, DataObject packet);

    @Override public final void receive(Part part) {
        try {
            Optional<DataObject> received;
            synchronized (packets) {
                if (closed) return;
                received = packets.accept(part);
            }
            received.ifPresent(packet -> accept(field(packet, "kind", String.class), number(packet, "epoch"), packet));
        } catch (IllegalArgumentException | java.util.NoSuchElementException malformed) {
            LOG.log(System.Logger.Level.DEBUG, "丢弃无效的数据库包", malformed);
        }
    }

    protected final void send(DataObject packet) {
        Iterable<Part> parts;
        synchronized (packets) {
            if (closed) return;
            parts = packets.split(packet);
        }
        parts.forEach(output);
    }

    protected static DataObject packet(String kind, long epoch) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("kind", kind, "epoch", epoch));
    }

    protected static <T> T field(DataObject data, String key, Class<T> type) {
        T value = optional(data, key, type);
        if (value == null) throw new IllegalArgumentException("缺少协议字段 " + key);
        return value;
    }

    protected static long number(DataObject packet, String key) {
        return field(packet, key, Long.class);
    }

    protected static <T> T optional(DataObject data, String key, Class<T> type) {
        return data.get(key).map(value -> value.toJava(type)).orElse(null);
    }

    @Override public void tick() {
        synchronized (packets) {
            if (!closed) packets.expire();
        }
    }

    @Override public void close() {
        synchronized (packets) {
            closed = true;
            packets.close();
        }
    }
}
