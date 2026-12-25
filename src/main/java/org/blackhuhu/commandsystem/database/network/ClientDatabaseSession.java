package org.blackhuhu.commandsystem.database.network;

import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.database.handle.CrossSideHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.bridge.GuardedBridge;
import org.blackhuhu.commandsystem.database.handle.BusinessData;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.jetbrains.annotations.ApiStatus;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** 同步按本端句柄协议生成镜像，服务器逐桥独立签发。玩家绑定只交换代次，不发送账号 UUID。 */
@ApiStatus.Internal
public final class ClientDatabaseSession extends DatabaseSession implements CrossSideHandle {
    private static final long TIMEOUT = TimeUnit.SECONDS.toNanos(30);
    private final LongSupplier clock;
    private final AtomicLong ids = new AtomicLong();
    private final UUID playerId;
    private final Map<Long, WeakReference<Mirror>> bridges = new LinkedHashMap<>();
    private final Map<Call, Waiting> pending = new LinkedHashMap<>();

    private record Call(long id, long sequence) {}
    private record Waiting(Mirror owner, long start, Result result) {}

    private static final class Result extends CompletableFuture<DataObject> {
        @Override public boolean cancel(boolean interrupt) {
            return complete(IssuedHandle.error("CANCELLED"));
        }
    }

    public ClientDatabaseSession(Executor main, BooleanSupplier connected, Consumer<Part> output, LongSupplier clock) {
        this(main, connected, output, clock, null);
    }

    public ClientDatabaseSession(Executor main, BooleanSupplier connected, Consumer<Part> output, LongSupplier clock,
                                 UUID playerId) {
        super(main, connected, output);
        this.clock = clock;
        this.playerId = playerId;
    }

    @Override void bind(UUID token, long generation, boolean firstAccount) {
        if (generation <= epoch || session != null && !token.equals(session)) return;
        // 同一连接首次建号只撤销旧的远端镜像。页面、客户端表及 Lua 实例继续使用原本地授权。
        boolean keepLocal = firstAccount && session != null && generation == epoch + 1;
        session = token;
        epoch = generation;
        reset("REAPPLY");
        if (!keepLocal) ClientManager.Lifecycle.bind(this, playerId);
    }

    private void reset(String code) {
        var old = List.copyOf(pending.values());
        pending.clear();
        var refs = List.copyOf(bridges.values());
        bridges.clear();
        refs.forEach(ref -> {
            var mirror = ref.get();
            if (mirror != null) mirror.mark.markDirty();
        });
        old.forEach(wait -> wait.result.complete(IssuedHandle.error(code)));
    }

    @Override public DataHandle getHandle(String key, DataObject request) {
        if (!live() || session == null) return IssuedHandle.reject("DISCONNECTED");
        if (!BusinessData.valid(request, true)) return IssuedHandle.reject("INVALID_INPUT");
        long generation = epoch;
        var client = ClientManager.getInstance();
        var copy = request == null ? null : request.copy();
        var declaration = IssuedHandle.issue(client.getRegistry(), client.getPlayerAccount(), key, copy, true);
        if (declaration.getBridges().isEmpty()) return declaration;
        var result = new LinkedHashMap<String, PermissionBridge>();
        declaration.getBridges().forEach((operation, local) ->
                result.put(operation, new Mirror(generation, key, copy, operation, local)));
        return generation == epoch && live() ? IssuedHandle.of(result) : IssuedHandle.reject("REAPPLY");
    }

    private final class Mirror implements PermissionBridge {
        private final long generation;
        private final String key, operation;
        private final DataObject request;
        private final PermissionBridge local;
        private final DirtyMarkTransfer mark = new DirtyMarkTransfer();
        private final BooleanSupplier dirty = () -> !valid() || mark.isDirty();
        private long id, sequence;

        Mirror(long generation, String key, DataObject request, String operation, PermissionBridge local) {
            this.generation = generation;
            this.key = key;
            this.request = request;
            this.operation = operation;
            this.local = local;
        }

        boolean valid() {
            return generation == epoch && live()
                    && (!(local instanceof GuardedBridge<?> guarded) || guarded.authorized());
        }

        @Override public BooleanSupplier getDirtyMark() { return dirty; }

        @Override public CompletionStage<Void> prepare() {
            return request("prepare", null).thenAccept(data -> {
                if (IssuedHandle.failed(data)) throw new IllegalStateException(field(data, "errorCode", String.class));
            });
        }

        @Override public CompletionStage<DataObject> call(DataObject input) { return request("call", input); }

        private CompletionStage<DataObject> request(String kind, DataObject input) {
            if (!valid()) return IssuedHandle.failure("REAPPLY");
            if (!BusinessData.valid(input, true)) return IssuedHandle.failure("INVALID_INPUT");
            var copy = input == null ? null : input.copy();
            var result = new Result();
            main.execute(() -> {
                if (result.isDone()) return;
                if (!valid()) { result.complete(IssuedHandle.error("REAPPLY")); return; }
                if (pending.size() >= MAX_PENDING || id == 0 && bridges.size() >= MAX_BRIDGES) {
                    result.complete(IssuedHandle.error("BUSY"));
                    return;
                }
                if (id == 0) {
                    id = ids.incrementAndGet();
                    bridges.put(id, new WeakReference<>(this));
                }
                var call = new Call(id, ++sequence);
                var packet = message(kind, id, sequence);
                packet.put("handle", key);
                packet.put("operation", operation);
                if (request != null) packet.put("request", request);
                if (copy != null) packet.put("input", copy);
                if (kind.equals("call")) mark.markClean();
                pending.put(call, new Waiting(this, clock.getAsLong(), result));
                if (!send(packet)) {
                    pending.remove(call);
                    mark.markDirty();
                    result.complete(IssuedHandle.error("SEND_FAILED"));
                }
            });
            return result;
        }
    }

    @Override void receive(String kind, long id, long seq, DataObject data) {
        if (kind.equals("dirty")) {
            var ref = bridges.get(id);
            var bridge = ref == null ? null : ref.get();
            if (bridge != null && bridge.valid()) bridge.mark.markDirty();
            return;
        }
        if (!kind.equals("result")) return;
        var result = field(data, "result", DataObject.class);
        var wait = pending.remove(new Call(id, seq));
        if (wait == null || wait.result.isDone()) return;
        if (!wait.owner.valid()) result = IssuedHandle.error("REAPPLY");
        if (IssuedHandle.failed(result)) wait.owner.mark.markDirty();
        wait.result.complete(result);
    }

    @Override public void tick() {
        super.tick();
        if (closed) return;
        long now = clock.getAsLong();
        var expired = new ArrayList<Waiting>();
        pending.values().removeIf(wait -> {
            if (wait.result.isDone()) return true;
            if (now - wait.start < TIMEOUT) return false;
            expired.add(wait);
            return true;
        });
        expired.forEach(wait -> {
            wait.owner.mark.markDirty();
            wait.result.complete(IssuedHandle.error("TIMEOUT"));
        });
        bridges.entrySet().removeIf(entry -> {
            if (entry.getValue().get() != null) return false;
            send(message("release", entry.getKey(), 0));
            return true;
        });
    }

    @Override public void close() {
        if (closed) return;
        super.close();
        reset("DISCONNECTED");
        ClientManager.Lifecycle.bind(null);
    }
}
