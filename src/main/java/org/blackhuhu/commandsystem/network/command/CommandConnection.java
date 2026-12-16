package org.blackhuhu.commandsystem.network.command;

import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.common.extensions.ICommonPacketListener;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandChannel;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandMessage;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandMessage.Open;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.network.ObjectParts;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.Versions;
import org.blackhuhu.commandsystem.util.data_object.transport.DataObjectTransferImpl;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/** 和同一监听器的数据库绑定同步换代。即使玩家 UUID 相同，也不能复用另一条连接。 */
public final class CommandConnection implements CommandChannel.Peer, AutoCloseable {
    private final ICommonPacketListener listener;
    private final BackendRegistry.Networked backend;
    private final CommandWire wire;
    private final DataObjectCodec codec;
    private final Supplier<Versions> versions;
    private final Supplier<ServerPlayer> player;
    private final boolean supported;
    private DataObjectTransferImpl incoming;
    private final DataObjectTransferImpl outgoing;
    private CommandChannel channel;
    private Open binding;
    private boolean closed;
    // 数据库包与指令包各自调度。只保留当前连接最新的握手及其清单，不缓存未鉴权请求。
    private Open pending;
    private CommandMessage.Catalog pendingCatalog;

    public CommandConnection(ICommonPacketListener listener, BackendRegistry backend, DataObjectCodec codec,
                             Supplier<Versions> versions, Supplier<ServerPlayer> player) {
        this.listener = listener;
        this.backend = (BackendRegistry.Networked) backend;
        this.codec = codec;
        this.versions = versions;
        this.player = player;
        supported = listener.hasChannel(CommandPayload.TYPE);
        wire = new CommandWire(codec);
        incoming = new DataObjectTransferImpl(codec, ObjectParts.limits(codec));
        outgoing = new DataObjectTransferImpl(codec, ObjectParts.limits(codec));
    }

    @Override public Optional<ServerPlayer> player() {
        return player == null ? Optional.empty() : Optional.ofNullable(player.get()).filter(p -> p.connection == listener);
    }

    private boolean connected() {
        return !closed && supported && listener.isAcceptingMessages()
                && listener.getConnection().getPacketListener() == listener;
    }

    private static boolean matches(Open open, Versions versions) {
        return open != null && versions != null && open.accountEpoch() == versions.epoch()
                && open.packVersion() == versions.pack();
    }

    @Override public boolean active() {
        return connected() && matches(binding, versions.get()) && (player == null || player().isPresent());
    }

    private void bind(Open next) {
        if (channel != null) channel.close();
        incoming.close();
        incoming = new DataObjectTransferImpl(codec, ObjectParts.limits(codec));
        binding = next;
        channel = backend.connect(next, this);
    }

    private void tryPending(Versions current) {
        if (pending == null || !matches(pending, current)) return;
        var next = pending;
        var catalog = pendingCatalog;
        pending = null;
        pendingCatalog = null;
        bind(next);
        if (catalog != null) channel.receive(catalog);
    }

    public void tick() {
        if (!connected()) return;
        incoming.expire();
        Versions current = versions.get();
        if (player != null && current != null && player().isPresent() && !matches(binding, current)) {
            long generation = binding == null ? 1 : binding.generation() + 1;
            bind(new Open(UUID.randomUUID(), generation, current.epoch(), current.pack()));
        }
        if (player == null) tryPending(current);
        if (channel != null) channel.tick();
    }

    @Override public void send(CommandMessage message) {
        if (!active() || !binding.sessionId().equals(message.sessionId()))
            throw new IllegalStateException("指令绑定已失效");
        for (var part : outgoing.split(wire.encode(message))) listener.send(new CommandPayload(part));
    }

    public void receive(CommandPayload payload) {
        if (!connected()) return;
        try {
            var complete = incoming.accept(payload.part());
            if (complete.isEmpty()) return;
            var message = wire.decode(complete.get());
            if (message instanceof Open open) {
                if (player != null) throw new IllegalArgumentException("客户端不能建立服务端会话");
                if (binding != null && open.generation() <= binding.generation()
                        || pending != null && open.generation() <= pending.generation()) return;
                pending = open;
                pendingCatalog = null;
                tryPending(versions.get());
            } else if (pending != null && pending.sessionId().equals(message.sessionId())) {
                if (message instanceof CommandMessage.Catalog catalog &&
                        (pendingCatalog == null || catalog.revision() > pendingCatalog.revision())) pendingCatalog = catalog;
                tryPending(versions.get());
            } else if (channel != null && active()) channel.receive(message);
        } catch (RuntimeException invalid) {
            com.mojang.logging.LogUtils.getLogger().warn("拒绝无效的指令消息", invalid);
            close();
            listener.disconnect(Component.translatable("multiplayer.disconnect.invalid_packet"));
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        pending = null;
        pendingCatalog = null;
        if (channel != null) channel.close();
        incoming.close();
        outgoing.close();
    }
}
