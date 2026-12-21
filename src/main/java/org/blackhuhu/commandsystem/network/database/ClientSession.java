package org.blackhuhu.commandsystem.network.database;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.database.handle.CrossSideHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.ClientManager;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.database.bridge.GuardedBridge;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;
import org.blackhuhu.commandsystem.database.cache.BakeQueue;
import org.blackhuhu.commandsystem.database.cache.BakeQueue.Product;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** 每个客户端连接独立配对请求。换号一次清空等待项、成品标识和镜像，不在包里传递账号。 */
public final class ClientSession extends DatabaseConnection implements CrossSideHandle {
    private record Request(long stamp, long sequence) {}
    private record Operation(String handle, String name, String variant) {}
    private record Pending(Mirror bridge, DataObject args, boolean prepare, long revision, Product known, Result result) {}

    private static final class Result extends CompletableFuture<DataObject> {
        @Override public boolean cancel(boolean mayInterruptIfRunning) {
            return complete(IssuedHandle.error("CANCELLED"));
        }
    }

    private final ClientManager client;
    private final BakeQueue worker;
    private final Consumer<CrossSideHandle> bind;
    private final Map<Long, WeakReference<Mirror>> bridges = new HashMap<>();
    private final Map<Operation, Product> products = new HashMap<>();
    private final Map<Request, Pending> pending = new ConcurrentHashMap<>();
    private long stamp;

    public ClientSession(ClientManager client, Consumer<CrossSideHandle> bind, Consumer<Part> output, BakeQueue worker) {
        super(output);
        this.client = client;
        this.bind = bind;
        this.worker = worker;
    }

    @Override public synchronized DataHandle getHandle(String key, DataObject request) {
        if (closed || epoch == 0) return IssuedHandle.rejected("DISCONNECTED");
        DataHandle description = client.call(key, request);
        if (description.getBridges().isEmpty()) return description;
        var mirrors = new LinkedHashMap<String, PermissionBridge>();
        var ids = new org.blackhuhu.commandsystem.util.data_object.DataObject();
        description.getBridges().forEach((name, local) -> {
            String variant = local instanceof GuardedBridge signed ? signed.variant() : null;
            var mirror = new Mirror(++stamp, new Operation(key, name, variant), local);
            bridges.put(stamp, new WeakReference<>(mirror));
            ids.put(name, stamp);
            mirrors.put(name, mirror);
        });
        var open = packet("open", epoch);
        open.put(Map.of("key", key, "bridges", ids));
        if (request != null) open.put("request", request);
        try {
            send(open);
            return new IssuedHandle(mirrors);
        } catch (RuntimeException error) {
            return IssuedHandle.rejected("TRANSFER_FAILED");
        }
    }

    /** 本端读取依赖某条跨端桥时，将服务端的失效通知传给仍在使用它的本地读取者。 */
    public static void watch(PermissionBridge bridge, DirtyMarkTransfer dirty) {
        if (bridge instanceof Mirror mirror) mirror.sources.watch(dirty);
    }

    private final class Mirror implements PermissionBridge {
        final long generation = epoch;
        final long id;
        final Operation operation;
        final PermissionBridge permission;
        final DirtyMarkTransfer dirty = new DirtyMarkTransfer();
        final ChangeSignal sources = new ChangeSignal();
        long sequence;
        volatile long revision;

        Mirror(long id, Operation operation, PermissionBridge permission) {
            this.id = id;
            this.operation = operation;
            this.permission = permission;
        }

        boolean valid(DataObject args, boolean prepare) {
            if (closed || generation != epoch) return false;
            return !(permission instanceof GuardedBridge local) || (prepare ? local.authorized() : local.accepts(args));
        }

        @Override public CompletionStage<Void> prepare() {
            return request(this, null, true).thenAccept(result -> {
                if (IssuedHandle.failed(result)) throw new IllegalStateException("跨端桥预加载失败");
            });
        }

        @Override public CompletionStage<DataObject> call(DataObject data) {
            return request(this, data, false);
        }

        @Override public BooleanSupplier getDirtyMark() {
            return dirty::isDirty;
        }
    }

    private synchronized CompletionStage<DataObject> request(Mirror bridge, DataObject args, boolean prepare) {
        if (!bridge.valid(args, prepare)) return CompletableFuture.completedFuture(IssuedHandle.error("REAPPLY"));
        var result = new Result();
        result.completeOnTimeout(IssuedHandle.error("TIMEOUT"), 30, TimeUnit.SECONDS);
        submit(bridge, args, prepare, result);
        return result;
    }

    private void submit(Mirror bridge, DataObject args, boolean prepare, Result result) {
        if (result.isDone()) return;
        if (!prepare) bridge.dirty.markClean();
        var key = new Request(bridge.id, ++bridge.sequence);
        var message = packet(prepare ? "prepare" : "call", epoch);
        message.put(Map.of("stamp", bridge.id, "sequence", key.sequence));
        if (args != null) message.put("data", args);
        Product known = prepare ? null : products.get(bridge.operation);
        if (known != null) message.put("cache", known.id());
        var entry = new Pending(bridge, args, prepare, bridge.revision, known, result);
        pending.put(key, entry);
        result.whenComplete((answer, failure) -> {
            pending.remove(key, entry);
            if (!prepare && (failure != null || IssuedHandle.failed(answer))) bridge.dirty.markDirty();
        });
        try {
            send(message);
        } catch (RuntimeException error) {
            result.complete(IssuedHandle.error("TRANSFER_FAILED"));
        }
    }

    @Override protected synchronized void accept(String kind, long generation, DataObject packet) {
        if (closed) return;
        if (kind.equals("bind") && generation > epoch) {
            epoch = generation;
            clear("REAPPLY");
            bind.accept(this);
            return;
        }
        if (generation == 0 || generation != epoch) return;
        switch (kind) {
            case "dirty" -> {
                var weak = bridges.get(number(packet, "stamp"));
                var mirror = weak == null ? null : weak.get();
                if (mirror != null) {
                    invalidate(mirror.operation);
                    mirror.revision++;
                    mirror.dirty.markDirty();
                    mirror.sources.changed();
                }
            }
            case "product" -> products.put(new Operation(field(packet, "key", String.class),
                    field(packet, "operation", String.class), null), new Product(field(packet, "cache", UUID.class),
                    field(packet, "value", DataObject.class)));
            case "reply" -> reply(packet);
            default -> { }
        }
    }

    private void reply(DataObject packet) {
        var key = new Request(number(packet, "stamp"), number(packet, "sequence"));
        var call = pending.get(key);
        if (call == null || call.result.isDone()) return;
        if (!call.bridge.valid(call.args, call.prepare)) {
            call.result.complete(IssuedHandle.error("REAPPLY"));
            return;
        }
        var id = optional(packet, "cache", UUID.class);
        var result = optional(packet, "value", DataObject.class);
        // 只有服务端明确标为读取的成功回包可以重取。写入即使触发了置脏也只执行一次。
        if (call.revision != call.bridge.revision && !call.prepare && Boolean.TRUE.equals(optional(packet, "read", Boolean.class))
                && (result == null || !IssuedHandle.failed(result))) {
            pending.remove(key, call);
            submit(call.bridge, call.args, false, call.result);
            return;
        }
        if (id != null && result != null && call.bridge.operation.variant != null && !IssuedHandle.failed(result)) {
            worker.receive(call.bridge.operation.handle, id, result,
                    () -> !closed && epoch == call.bridge.generation && call.revision == call.bridge.revision
                            && !call.result.isDone())
                    .whenComplete((data, failure) -> baked(key, call, id, data, failure));
            return;
        }
        complete(call, id, result);
    }

    private synchronized void baked(Request key, Pending call, UUID id, DataObject value, Throwable failure) {
        if (pending.get(key) != call || call.result.isDone()) return;
        if (!call.bridge.valid(call.args, false)) {
            call.result.complete(IssuedHandle.error("REAPPLY"));
        } else if (call.revision != call.bridge.revision) {
            pending.remove(key, call);
            submit(call.bridge, call.args, false, call.result);
        } else if (failure != null || IssuedHandle.failed(value)) {
            call.result.complete(failure == null && value != null ? value : IssuedHandle.error("BAKE_FAILED"));
        } else {
            complete(call, id, value);
        }
    }

    private void complete(Pending call, UUID id, DataObject result) {
        if (id != null) {
            if (result == null && call.known != null && call.known.id().equals(id)) result = call.known.data();
            if (result != null && !call.bridge.dirty.isDirty()) {
                products.put(call.bridge.operation, new Product(id, result));
                if (call.bridge.operation.variant != null)
                    result = org.blackhuhu.commandsystem.util.data_object.DataObject.copyOf(result);
            }
        }
        call.result.complete(result == null ? IssuedHandle.error("MISSING_RESULT") : result);
    }

    private void invalidate(Operation operation) {
        var old = products.remove(operation);
        if (old != null && operation.variant != null) worker.forgetReceived(operation.handle, old.id());
    }

    @Override public synchronized void tick() {
        super.tick();
        bridges.entrySet().removeIf(entry -> {
            if (entry.getValue().get() != null) return false;
            send(packet("forget", epoch).withLocal("stamp", entry.getKey()));
            return true;
        });
    }

    private void clear(String reason) {
        for (var weak : bridges.values()) {
            var bridge = weak.get();
            if (bridge != null) bridge.dirty.markDirty();
        }
        products.clear();
        worker.releaseReceived();
        bridges.clear();
        stamp = 0;
        for (var call : List.copyOf(pending.values())) call.result.complete(IssuedHandle.error(reason));
    }

    @Override public synchronized void close() {
        if (closed) return;
        super.close();
        clear("DISCONNECTED");
        bind.accept(null);
    }
}
