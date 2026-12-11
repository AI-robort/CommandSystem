package org.blackhuhu.commandsystem.network.database;

import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type;
import net.neoforged.neoforge.common.extensions.ICommonPacketListener;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer;
import org.blackhuhu.commandsystem.util.data_object.transport.DataObjectTransferImpl;

import java.util.Optional;
import java.util.function.Consumer;

/** 只在当前 PLAY 连接生效。入站重组由游戏主线程串行执行，出站允许从异步调用发起。 */
final class DatabaseChannel implements AutoCloseable {
    final ICommonPacketListener listener;
    private final Type<DatabasePayload> outboundType;
    private final DataObjectTransfer incoming;
    private final DataObjectTransfer outgoing;
    private final boolean supported;
    private volatile boolean closed;

    DatabaseChannel(ICommonPacketListener listener, Type<DatabasePayload> outboundType, DataObjectCodec codec) {
        this.listener = listener;
        this.outboundType = outboundType;
        this.supported = listener.hasChannel(outboundType);
        var limits = limits(codec);
        incoming = new DataObjectTransferImpl(codec, limits);
        outgoing = new DataObjectTransferImpl(codec, limits);
    }

    static DataObjectTransfer.Limits limits(DataObjectCodec codec) {
        int size = DatabasePayload.PART_BYTES;
        int max = codec.limits().objectBytes();
        return new DataObjectTransfer.Limits(size, Math.ceilDiv(max, size), 16, 2L * max, 30_000);
    }

    boolean active() {
        return !closed && listener.isAcceptingMessages() && listener.getConnection().getPacketListener() == listener;
    }

    void receive(DatabasePayload payload, Consumer<DataObject> target) {
        if (!active() || !supported) return;
        Optional<DataObject> message;
        try {
            message = incoming.accept(payload.part());
        } catch (IllegalArgumentException invalid) {
            listener.disconnect(Component.translatable("multiplayer.disconnect.invalid_packet"));
            return;
        }
        message.ifPresent(target);
    }

    synchronized void send(DataObject object) {
        if (closed) throw new IllegalStateException("数据库连接已关闭");
        if (!supported) throw new UnsupportedOperationException("对端未启用数据库通信");
        // 编码失败直接报告给发起方，实际发包时复核连接，防止旧任务发到重连后的玩家。
        var parts = outgoing.split(object);
        listener.getMainThreadEventLoop().execute(() -> {
            if (active()) {
                for (var part : parts) listener.send(new DatabasePayload(outboundType, part));
            }
        });
    }

    void expire() {
        incoming.expire();
    }

    @Override
    public synchronized void close() {
        closed = true;
        incoming.close();
        outgoing.close();
    }
}
