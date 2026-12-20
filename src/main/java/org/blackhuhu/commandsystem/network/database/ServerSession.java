package org.blackhuhu.commandsystem.network.database;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.database.handle.CrossSideHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.database.bridge.GuardedBridge;
import org.blackhuhu.commandsystem.database.cache.BakeQueue;
import org.blackhuhu.commandsystem.database.cache.BakeSnapshot;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 在服务端主线程维护当前连接的授权桥。只有异步业务运行在其他线程，回包前再次核对绑定。 */
public final class ServerSession extends DatabaseConnection {
    private static final int MAX_BRIDGES = 4096;
    private final Supplier<CrossSideHandle> playerEntry;
    private final Supplier<List<String>> bakeKeys;
    private final Executor main;
    private final Map<Long, Lease> bridges = new HashMap<>();
    private CrossSideHandle entry;
    private long lastStamp;
    // 每条连接只留最近一份回包。防重依赖各桥序号，不依赖结果是否还在。
    private Reply lastReply;

    private static final class Lease {
        final PermissionBridge bridge;
        long sequence;
        Lease(PermissionBridge bridge) { this.bridge = bridge; }
    }

    private record Reply(Lease lease, long sequence, DataObject message, DataObject arguments, boolean prepare) {}

    public ServerSession(Supplier<CrossSideHandle> playerEntry, Supplier<List<String>> bakeKeys,
                         Consumer<Part> output, Executor main) {
        super(output);
        this.playerEntry = playerEntry;
        this.bakeKeys = bakeKeys;
        this.main = main;
    }

    public void bind() {
        bridges.clear();
        lastReply = null;
        lastStamp = 0;
        entry = playerEntry.get();
        send(packet("bind", ++epoch));
        sendProducts();
    }

    /** 只从玩家入口查找能获准使用的已有成品，系统私有成品不属于这张表。 */
    public void sendProducts() {
        long generation = epoch;
        for (String key : bakeKeys.get()) {
            var handle = entry.getHandle(key, null);
            handle.getBridges().forEach((name, target) -> {
                if (!(target instanceof GuardedBridge bridge)) return;
                bridge.existingProduct().thenAccept(product -> {
                    if (product == null) return;
                    main.execute(() -> {
                        if (closed || generation != epoch || product != bridge.product(null)) return;
                        if (!BakeSnapshot.complete(product.data())) return;
                        var message = packet("product", generation);
                        message.put(Map.of("key", key, "operation", name, "cache", product.id(), "value", product.data()));
                        send(message);
                    });
                });
            });
        }
    }

    @Override protected void accept(String kind, long generation, DataObject packet) {
        if (generation != epoch || generation == 0) return;
        switch (kind) {
            case "open" -> open(packet);
            case "call", "prepare" -> call(packet, kind.equals("prepare"));
            case "forget" -> {
                var removed = bridges.remove(number(packet, "stamp"));
                if (lastReply != null && lastReply.lease == removed) lastReply = null;
            }
            default -> { }
        }
    }

    private void open(DataObject packet) {
        String key = field(packet, "key", String.class);
        var requested = field(packet, "bridges", DataObject.class).values();
        if (requested.isEmpty() || requested.size() > MAX_BRIDGES - bridges.size()) return;
        var handle = entry.getHandle(key, optional(packet, "request", DataObject.class));
        long generation = epoch;
        requested.forEach((name, value) -> {
            Long stamp = value.toJava(Long.class);
            if (stamp == null || stamp <= lastStamp) return;
            lastStamp = stamp;
            var bridge = handle.getBridges().get(name);
            if (bridge == null) return;
            var lease = new Lease(bridge);
            bridges.put(stamp, lease);
            if (bridge instanceof GuardedBridge local) local.onDirty(() -> main.execute(() -> {
                if (!closed && generation == epoch && bridges.get(stamp) == lease)
                    send(packet("dirty", generation).withLocal("stamp", stamp));
            }));
        });
    }

    private void call(DataObject packet, boolean prepare) {
        long stamp = number(packet, "stamp");
        long seq = number(packet, "sequence");
        var lease = bridges.get(stamp);
        if (lease == null || seq <= 0) {
            send(reply(stamp, seq, IssuedHandle.error("DENIED")));
            return;
        }
        // 同一条连接按发送顺序接收请求，异步回包可乱序。保留高水位，旧序号永不重复执行。
        if (seq <= lease.sequence) {
            var last = lastReply;
            if (last != null && last.lease == lease && last.sequence == seq &&
                    lease.bridge instanceof GuardedBridge bridge &&
                    (last.prepare ? bridge.authorized() : bridge.accepts(last.arguments))) send(last.message);
            return;
        }
        var args = optional(packet, "data", DataObject.class);
        var known = optional(packet, "cache", UUID.class);
        lease.sequence = seq;
        long generation = epoch;
        CompletionStage<DataObject> result;
        try {
            result = prepare ? lease.bridge.prepare().thenApply(unused -> new org.blackhuhu.commandsystem.util.data_object.DataObject())
                    : lease.bridge.call(args);
        } catch (RuntimeException failure) {
            result = java.util.concurrent.CompletableFuture.failedFuture(failure);
        }
        result.whenComplete((value, failure) -> main.execute(() -> {
            if (closed || generation != epoch || bridges.get(stamp) != lease) return;
            DataObject answer = value;
            BakeQueue.Product cached = null;
            if (failure != null || value == null) answer = IssuedHandle.error(prepare ? "PREPARE_FAILED" : "CALL_FAILED");
            else if (lease.bridge instanceof GuardedBridge local) {
                if (!(prepare ? local.authorized() : local.accepts(args))) answer = IssuedHandle.error("REAPPLY");
                else if (!prepare && local.usesCache(args) && !IssuedHandle.failed(value)) {
                    cached = local.product(args);
                    // 未通过完整性检查的本地结果不能再走会静默跳过字段的普通网络编码。
                    if (cached == null || cached.data() != value || !BakeSnapshot.complete(value))
                        answer = IssuedHandle.error("NOT_TRANSFERABLE");
                }
            }
            var response = reply(stamp, seq, answer);
            if (!prepare && lease.bridge instanceof GuardedBridge bridge && bridge.reading())
                response.put("read", true);
            if (cached != null && cached.data() == answer) {
                response.put("cache", cached.id());
                if (cached.id().equals(known)) response = response.without("value");
            }
            try {
                send(response);
            } catch (IllegalArgumentException invalid) {
                response = reply(stamp, seq, IssuedHandle.error("TRANSFER_FAILED"));
                send(response);
            }
            if (seq == lease.sequence) lastReply = new Reply(lease, seq, response, args, prepare);
        }));
    }

    private DataObject reply(long stamp, long seq, DataObject result) {
        var response = packet("reply", epoch);
        response.put(Map.of("stamp", stamp, "sequence", seq, "value", result));
        return response;
    }

    @Override public void close() {
        super.close();
        bridges.clear();
        lastReply = null;
        entry = null;
    }
}
