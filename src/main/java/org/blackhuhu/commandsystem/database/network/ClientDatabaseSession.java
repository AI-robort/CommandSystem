package org.blackhuhu.commandsystem.database.network;

import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.database.handle.CrossSideHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.chunk.TerrainStream;
import org.blackhuhu.commandsystem.database.bridge.GuardedBridge;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;
import org.blackhuhu.commandsystem.database.handle.BusinessData;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.subsystem.control_pack.ControlPack;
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

/** 同步按本端句柄协议生成镜像，服务端逐桥签发。绑定通知同步代次与包键，不携带账号 UUID。 */
@ApiStatus.Internal
public final class ClientDatabaseSession extends DatabaseSession implements CrossSideHandle {
    private static final long TIMEOUT = TimeUnit.SECONDS.toNanos(30);
    private final LongSupplier clock;
    private final AtomicLong ids = new AtomicLong();
    private final UUID playerId;
    private TerrainStream.Client terrain;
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

    @Override void bind(UUID token, long generation, DataObject notice) {
        if (generation <= epoch || session != null && !token.equals(session)) return;
        boolean next = session != null && generation == epoch + 1;
        boolean first = notice.get("firstAccount").map(v -> v.toJava(Boolean.class)).orElse(false);
        String key = notice.get(ControlPack.SELECTION).map(v -> v.toJava(String.class)).orElse(null);
        var call = new Call(field(notice, "bridge", Long.class), field(notice, "seq", Long.class));
        boolean selected = next && key != null && call.id > 0 && call.sequence > 0;
        var confirmed = selected ? pending.remove(call) : null;
        var revoke = detach("REAPPLY");
        session = token;
        epoch = generation;
        // 选包保留本地 player 的页面。换号和断线仍隔离旧的本地运行态。
        ClientManager.Lifecycle.bind(this, playerId, key, next && (first || selected));
        revoke.run();
        if (confirmed != null) {
            var owner = confirmed.owner;
            confirmed.result.complete(ControlPack.KEY.equals(owner.key) && "select".equals(owner.operation)
                    ? new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of(ControlPack.SELECTION, key))
                    : IssuedHandle.error("REAPPLY"));
        }
    }

    /** 先摘除旧代次，再发布同步值。置脏回调里发起的新查询不能被这次重置误删。 */
    private Runnable detach(String code) {
        if (terrain != null) terrain.close();
        terrain = null;
        var old = List.copyOf(pending.values());
        pending.clear();
        var refs = List.copyOf(bridges.values());
        bridges.clear();
        return () -> {
            refs.forEach(ref -> {
                var mirror = ref.get();
                if (mirror != null) mirror.mark.markDirty();
            });
            old.forEach(wait -> wait.result.complete(IssuedHandle.error(code)));
        };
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

    /** 本地组合读取只订阅已签发的镜像。通知不携带内容，外部仍持有自己的标记。 */
    public static void watch(PermissionBridge bridge, DirtyMarkTransfer dirty) {
        if (!(bridge instanceof Mirror mirror)) throw new IllegalArgumentException("需要本端跨端镜像");
        mirror.changes.watch(dirty);
        if (mirror.dirty.getAsBoolean()) dirty.markDirty();
    }

    private final class Mirror implements PermissionBridge {
        private final long generation;
        private final String key, operation;
        private final DataObject request;
        private final PermissionBridge local;
        private final ChangeSignal changes = new ChangeSignal();
        private final DirtyMarkTransfer mark = new DirtyMarkTransfer(changes::changed);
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
        if (kind.equals("terrain")) {
            if (terrain == null) terrain = new TerrainStream.Client(main);
            terrain.receive(field(data, "data", DataObject.class));
            return;
        }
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
        detach("DISCONNECTED").run();
        ClientManager.Lifecycle.bind(null);
    }
}
