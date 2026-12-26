package org.blackhuhu.commandsystem.database.network;

import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.database.network.DatabaseChannel;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.database.handle.BusinessData;
import org.blackhuhu.commandsystem.network.ObjectParts;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.data_object.transport.DataObjectTransfer;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** 会话的收发、分段缓存和等待表都归所属逻辑端主线程。令牌只代表本次连接。 */
abstract class DatabaseSession implements DatabaseChannel {
    static final int MAX_BRIDGES = 1024;
    static final int MAX_PENDING = 256;
    final Executor main;
    private final BooleanSupplier connected;
    private final Consumer<Part> output;
    private final DataObjectTransfer packets;
    volatile boolean closed;
    volatile UUID session;
    volatile long epoch;

    DatabaseSession(Executor main, BooleanSupplier connected, Consumer<Part> output) {
        this.main = main;
        this.connected = connected;
        this.output = output;
        var codec = DataObjectTypeRegister.shared();
        packets = new DataObjectTransfer(codec, ObjectParts.limits(codec));
    }

    final boolean live() { return !closed && connected.getAsBoolean(); }

    /** 仅用于本连接的请求过期检查。建号、同包重选和切号都会改变代次。 */
    public final long generation() { return live() ? epoch : 0; }

    final DataObject message(String kind, long bridge, long sequence) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of(
                "kind", kind, "session", session, "epoch", epoch, "bridge", bridge, "seq", sequence));
    }

    final boolean send(DataObject message) {
        if (!live() || !BusinessData.valid(message, true)) return false;
        try {
            packets.split(message).forEach(output);
            return true;
        } catch (RuntimeException invalid) {
            System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING, "数据库消息发送失败", invalid);
            return false;
        }
    }

    static <T> T field(DataObject data, String key, Class<T> type) { return data.get(key).orElseThrow().toJava(type); }

    static DataObject optional(DataObject data, String key) {
        return data.get(key).map(v -> v.toJava(DataObject.class)).orElse(null);
    }

    @Override public final void receive(Part part) {
        if (!live()) return;
        try {
            packets.accept(part).ifPresent(data -> {
                var token = field(data, "session", UUID.class);
                var generation = field(data, "epoch", Long.class);
                var kind = field(data, "kind", String.class);
                if ("bind".equals(kind)) {
                    bind(token, generation, data);
                    return;
                }
                if (!token.equals(session) || generation != epoch) return;
                long id = field(data, "bridge", Long.class);
                long seq = field(data, "seq", Long.class);
                if (id > 0 && seq >= 0) receive(kind, id, seq, data);
            });
        } catch (IllegalArgumentException | java.util.NoSuchElementException | ClassCastException malformed) {
            // 只丢弃当前错误消息，其他请求和分段继续有效。
        }
    }

    void bind(UUID token, long generation, DataObject notice) {}
    abstract void receive(String kind, long id, long seq, DataObject data);

    @Override public void tick() {
        if (!live()) close();
        else packets.expire();
    }

    @Override public void close() {
        closed = true;
        packets.close();
    }
}
