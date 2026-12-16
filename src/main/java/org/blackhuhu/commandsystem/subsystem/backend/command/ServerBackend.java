package org.blackhuhu.commandsystem.subsystem.backend.command;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.backend.command.CommandDispatcher;
import org.blackhuhu.commandsystem.api.backend.command.CommandSource;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandMessage;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** 每服一条有界队列。主线程只处理同步帧，异步动作不占用队首。 */
public final class ServerBackend extends BackendRegistryImpl implements BackendRegistry.Server, CommandDispatcher.Remote {
    private record Request(CallOrigin source, String input, DirtyMarkTransfer dirty,
                           CompletableFuture<DataObject> result) {}
    private final ArrayDeque<Request> queue = new ArrayDeque<>();
    private final Set<Request> pending = new HashSet<>();
    private final CompletableFuture<Void> termination = new CompletableFuture<>();
    private volatile State state = State.OPEN;
    private MinecraftServer server;
    private ServerDatabaseRegistryImpl master;
    private Request running;

    public ServerBackend(DataObjectCodec objects, Supplier<Side> caller, Supplier<ServerDatabaseRegistry> database) {
        super(Side.SERVER, objects, caller, database);
    }

    public void attach(MinecraftServer server, ServerDatabaseRegistryImpl database) {
        if (this.server != null) throw new IllegalStateException("已绑定服务器");
        this.server = Objects.requireNonNull(server);
        master = Objects.requireNonNull(database);
    }

    @Override public CommandDispatcher dispatcher() { return this; }
    @Override public State state() { return state; }
    @Override public CompletionStage<Void> termination() { return termination.minimalCompletionStage(); }

    /** 服务端入口从真实连接签发，只在该连接和该次账号绑定内可用。 */
    public CommandSource player(ServerPlayer player, Side caller) {
        if (server == null || !server.isSameThread() || player.server != server || caller == Side.COMMON)
            throw new SecurityException("无效的调用来源");
        var connection = Objects.requireNonNull(player.connection);
        var id = player.getUUID();
        var view = master.forConnection(id, connection::isAcceptingMessages);
        return new CallOrigin(this, caller, CommandSource.Kind.PLAYER, id, view.boundAccountId(),
                view, view.boundAccountId() == null ? null : view, null, server, () -> server.getPlayerList().getPlayer(id),
                () -> view.bindingLive() && connection.isAcceptingMessages());
    }

    /** 仅本地宿主可签发独立主体。无玩家绑定，不能通过此入口借用玩家账号。 */
    public CommandSource virtualPlayer(UUID id, BooleanSupplier alive) {
        return new CallOrigin(this, Side.SERVER, CommandSource.Kind.VIRTUAL_PLAYER, Objects.requireNonNull(id),
                null, null, null, null, server, () -> null, Objects.requireNonNull(alive));
    }

    public CommandSource system() {
        return new CallOrigin(this, Side.SERVER, CommandSource.Kind.SYSTEM, null,
                null, null, null, null, server, () -> null, () -> state == State.OPEN);
    }

    @Override public CompletionStage<DataObject> execute(String input, DirtyMarkTransfer dirty) {
        // 独立宿主可通过构造器绑定来源。游戏中的服务端没有隐式系统身份。
        return server == null ? super.execute(input, dirty) : results.reject(Code.FORBIDDEN);
    }

    @Override public CompletionStage<DataObject> executeForAccount(ServerDatabaseRegistry database, String input,
                                                                  DirtyMarkTransfer dirty) {
        if (server == null) return super.executeForAccount(database, input, dirty);
        if (!(database instanceof ServerDatabaseRegistryImpl view) || !view.boundTo(master) || !valid(view))
            return results.reject(Code.FORBIDDEN);
        UUID id = view.boundPlayerId();
        var source = new CallOrigin(this, Side.SERVER, CommandSource.Kind.PLAYER, id, view.boundAccountId(),
                view, view, null, server, () -> server.getPlayerList().getPlayer(id), () -> valid(view));
        return execute(source, input, dirty);
    }

    @Override void onMain(Runnable action) {
        if (server == null || server.isSameThread()) action.run();
        else server.execute(action);
    }

    @Override public CompletionStage<DataObject> executeRemote(CommandSource source, CommandMessage.Request request,
                                                               DirtyMarkTransfer dirty) {
        var link = channel(request.sessionId());
        if (!(source instanceof CallOrigin issuer) || issuer.host != this || issuer.side() != Side.CLIENT
                || issuer.kind() != CommandSource.Kind.PLAYER || link == null || !link.live()
                || !issuer.id().equals(link.playerId()) || issuer.player.get() != link.player())
            return results.reject(Code.FORBIDDEN);
        RemoteCall call = link.accepted(request);
        if (call == null || (request.subscriptionId() != 0) != (dirty != null))
            return results.reject(Code.FORBIDDEN);
        return execute(issuer.remote(call), request.input(), dirty);
    }

    @Override public synchronized CompletionStage<DataObject> execute(CommandSource source, String input,
                                                                      DirtyMarkTransfer dirty) {
        if (!(source instanceof CallOrigin issued) || issued.host != this || issued.server != server)
            return results.reject(Code.FORBIDDEN);
        if (issued.side() == Side.CLIENT && issued.remote == null) return results.reject(Code.FORBIDDEN);
        if (state != State.OPEN || queue.size() + pending.size() >= 1024) return results.reject(Code.UNAVAILABLE);
        var request = new Request(issued, input, dirty, new CompletableFuture<>());
        queue.addLast(request);
        return request.result.minimalCompletionStage();
    }

    public void tick() {
        if (server != null && !server.isSameThread()) throw new IllegalStateException("需要服务器主线程");
        long start = System.nanoTime();
        for (int i = 0; i < 64 && (i == 0 || System.nanoTime() - start < 2_000_000L); i++) {
            Request next;
            synchronized (this) {
                if (running != null || state != State.OPEN || queue.isEmpty()) return;
                running = next = queue.removeFirst();
            }
            try {
                var origin = next.source;
                if (origin.remote != null && !origin.remote.canRun()) {
                    next.result.complete(results.error(Code.UNAVAILABLE));
                    continue;
                }
                if (origin.kind() == CommandSource.Kind.PLAYER && origin.player.get() == null) {
                    next.result.complete(results.error(Code.FORBIDDEN));
                    continue;
                }
                var response = dispatchIssued(origin, next.input, next.dirty);
                synchronized (this) { pending.add(next); }
                response.whenComplete((result, error) -> onMain(() -> {
                    synchronized (this) { pending.remove(next); }
                    if (!origin.live()) next.result.complete(results.error(Code.FORBIDDEN));
                    else if (error != null) next.result.complete(results.failure(Code.INTERNAL, "指令回执", error));
                    else next.result.complete(result);
                }));
            } catch (RuntimeException failure) {
                next.result.complete(results.failure(Code.INTERNAL, "指令队列", failure));
            } finally {
                synchronized (this) {
                    running = null;
                    if (state != State.OPEN) stopWaiting();
                }
            }
        }
    }

    @Override synchronized void storageFailure(Exception cause) {
        super.storageFailure(cause);
        if (state == State.OPEN) state = State.FAILED;
        if (running == null) stopWaiting();
    }

    private void stopWaiting() {
        var abandoned = new ArrayList<>(queue);
        abandoned.addAll(pending);
        queue.clear();
        pending.clear();
        for (var request : abandoned) request.result.complete(results.error(Code.UNAVAILABLE));
        termination.complete(null);
    }

    @Override public synchronized void close() {
        state = State.CLOSED;
        if (running == null) stopWaiting();
    }

    @Override public void saveOnRelease() {
        close();
        super.saveOnRelease();
    }
}
