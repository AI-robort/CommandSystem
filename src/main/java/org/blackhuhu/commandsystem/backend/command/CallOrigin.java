package org.blackhuhu.commandsystem.backend.command;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.blackhuhu.commandsystem.api.backend.command.CommandSource;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandChannel;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.database.identity.DatabaseIdentityImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** 只由宿主构造。标识用于描述来源，连接与绑定校验始终使用本次捕获的对象。 */
final class CallOrigin implements CommandSource {
    final CommandRuntime host;
    final ServerDatabaseRegistry account;
    final DatabaseRegistryImpl database;
    final RenderContext gui;
    final MinecraftServer server;
    final Supplier<ServerPlayer> player;
    private final Side side;
    private final Kind kind;
    private final UUID id;
    private final UUID accountId;
    private final BooleanSupplier valid;
    final CommandLink outbound;
    final RemoteCall remote;

    DatabaseIdentityImpl identity() {
        if (database == null) return null;
        Object scope = gui != null ? gui : remote != null ? remote.channel : host.identityScope;
        var card = database.identity();
        if (!Objects.equals(accountId, card.accountId().orElse(null))
                || kind == Kind.PLAYER && !Objects.equals(id, card.playerId().orElse(null)))
            throw new SecurityException("数据库与调用来源不符");
        return card.restrict(scope, valid);
    }

    CallOrigin remote(RemoteCall request) {
        var channel = request.channel;
        var original = valid;
        return new CallOrigin(host, side, kind, id, accountId, database, account, gui, server, player,
                () -> original.getAsBoolean() && channel.state() != CommandChannel.State.CLOSED, request);
    }

    CallOrigin(CommandRuntime host, Side side, Kind kind, UUID id, UUID accountId,
               DatabaseRegistryImpl database, ServerDatabaseRegistry account, RenderContext gui,
               MinecraftServer server, Supplier<ServerPlayer> player, BooleanSupplier valid) {
        this(host, side, kind, id, accountId, database, account, gui, server, player, valid, null);
    }

    private CallOrigin(CommandRuntime host, Side side, Kind kind, UUID id, UUID accountId,
                       DatabaseRegistryImpl database, ServerDatabaseRegistry account, RenderContext gui,
                       MinecraftServer server, Supplier<ServerPlayer> player, BooleanSupplier valid, RemoteCall remote) {
        this.host = host;
        this.remote = remote;
        outbound = host.outbound(id);
        this.side = side;
        this.kind = kind;
        this.id = id;
        this.accountId = accountId;
        this.account = account;
        this.database = database;
        this.gui = gui;
        this.server = server;
        this.player = player;
        // 身份证只保留原绑定的存活检查，避免间接保留整次指令和回执。
        this.valid = () -> {
            try {
                return (gui == null || gui.isOpen()) && valid.getAsBoolean();
            } catch (SecurityException | IllegalStateException expired) {
                return false;
            }
        };
    }

    boolean live() { return valid.getAsBoolean(); }

    @Override public Side side() { return side; }
    @Override public Kind kind() { return kind; }
    @Override public UUID id() { return id; }
    @Override public Optional<UUID> accountId() { return Optional.ofNullable(accountId); }
}
