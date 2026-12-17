package org.blackhuhu.commandsystem.backend.command;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry.Code;
import org.blackhuhu.commandsystem.api.backend.command.CommandDispatcher;
import org.blackhuhu.commandsystem.api.backend.command.CommandSource;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandMessage;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.util.Side;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.function.Supplier;

/** 每服一条有界队列。主线程只处理同步帧，异步动作不占用队首。 */
public final class ServerCommandDispatcher implements CommandDispatcher.Remote {
    private record Request(CallOrigin source, String input, DirtyMarkTransfer dirty,
                           CompletableFuture<DataObject> result) {}
    private final ArrayDeque<Request> queue = new ArrayDeque<>();
    private final Set<Request> pending = new HashSet<>();
    private final CompletableFuture<Void> termination = new CompletableFuture<>();
    private volatile State state = State.OPEN;
    private final CommandRuntime runtime;
    private final CommandResults results;
    private final Supplier<MinecraftServer> currentServer;
    private final Function<ServerPlayer, CommandSource> remotePlayer;
    private Request running;

    ServerCommandDispatcher(CommandRuntime runtime, Supplier<MinecraftServer> server,
                            Function<ServerPlayer, CommandSource> remotePlayer) {
        this.runtime = runtime;
        this.results = runtime.results;
        this.currentServer = Objects.requireNonNull(server);
        this.remotePlayer = Objects.requireNonNull(remotePlayer);
    }

    MinecraftServer server() { return currentServer.get(); }
    @Override public State state() { return state; }
    @Override public CompletionStage<Void> termination() { return termination.minimalCompletionStage(); }

    CompletionStage<DataObject> inbound(CommandLink channel, CommandMessage.Request request, DirtyMarkTransfer dirty) {
        var player = channel.player();
        if (player == null) return results.reject(Code.FORBIDDEN);
        return executeRemote(remotePlayer.apply(player), request, dirty);
    }

    @Override public CompletionStage<DataObject> executeRemote(CommandSource source, CommandMessage.Request request,
                                                               DirtyMarkTransfer dirty) {
        var link = runtime.channel(request.sessionId());
        if (!(source instanceof CallOrigin issuer) || issuer.host != runtime || issuer.side() != Side.CLIENT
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
        if (!(source instanceof CallOrigin issued) || issued.host != runtime || issued.server != server())
            return results.reject(Code.FORBIDDEN);
        if (issued.side() == Side.CLIENT && issued.remote == null) return results.reject(Code.FORBIDDEN);
        if (state != State.OPEN || queue.size() + pending.size() >= 1024) return results.reject(Code.UNAVAILABLE);
        var request = new Request(issued, input, dirty, new CompletableFuture<>());
        queue.addLast(request);
        return request.result.minimalCompletionStage();
    }

    public void tick() {
        var server = server();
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
                var response = runtime.dispatchIssued(origin, next.input, next.dirty);
                synchronized (this) { pending.add(next); }
                response.whenComplete((result, error) -> runtime.onMain(() -> {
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

    synchronized void storageFailure() {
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
}
