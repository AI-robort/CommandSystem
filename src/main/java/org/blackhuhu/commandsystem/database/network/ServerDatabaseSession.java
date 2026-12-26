package org.blackhuhu.commandsystem.database.network;

import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.database.handle.CrossSideHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.chunk.TerrainStream;
import org.blackhuhu.commandsystem.database.bridge.GuardedBridge;
import org.blackhuhu.commandsystem.database.handle.BusinessData;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.subsystem.control_pack.ControlPack;
import org.jetbrains.annotations.ApiStatus;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** 每条玩家连接一份。只接受服务端选定的玩家绑定，不从请求中读取身份或账号。 */
@ApiStatus.Internal
public final class ServerDatabaseSession extends DatabaseSession {
    private final UUID player;
    private CrossSideHandle issuer;
    private boolean bound;
    private TerrainStream.Server terrain;
    private final Map<Long, Binding> bridges = new LinkedHashMap<>();
    private final Set<Long> recent = new HashSet<>();
    private long highest;
    private int pending;

    private static final class Binding {
        final PermissionBridge bridge;
        final Set<Long> seen = new HashSet<>();
        long last;
        long replySeq;
        DataObject reply;

        Binding(PermissionBridge bridge) { this.bridge = bridge; }

        boolean valid() { return !(bridge instanceof GuardedBridge<?> guarded) || guarded.authorized(); }

        void detach() {
            if (bridge instanceof GuardedBridge<?> guarded) guarded.onDirty(null);
        }
    }

    public ServerDatabaseSession(UUID player, Executor main, BooleanSupplier connected, Consumer<Part> output) {
        super(main, connected, output);
        this.player = player;
        session = UUID.randomUUID();
    }

    public UUID player() { return player; }

    public void bind() {
        bind(0, 0);
    }

    private void bind(long id, long seq) {
        if (!live()) return;
        reset();
        var binding = ServerAccountManager.Lifecycle.binding(player);
        issuer = binding.issuer();
        boolean firstAccount = epoch > 0 && !bound && binding.bound();
        bound = binding.bound();
        epoch++;
        // 新绑定和触发换绑的回执同包抵达，避免旧代次先失效导致成功调用被误报为失败。
        var notice = message("bind", id, seq);
        if (binding.pack() != null) notice.put(ControlPack.SELECTION, binding.pack());
        if (firstAccount) notice.put("firstAccount", true);
        send(notice);
        if (bound && main instanceof net.minecraft.server.MinecraftServer server) {
            terrain = new TerrainStream.Server(player, server, data -> {
                var update = message("terrain", 1, 0);
                update.put("data", data);
                return send(update);
            });
        }
    }

    private void reset() {
        if (terrain != null) terrain.close();
        terrain = null;
        bridges.values().forEach(Binding::detach);
        bridges.clear();
        recent.clear();
        pending = 0;
        highest = 0;
    }

    @Override void receive(String kind, long id, long seq, DataObject data) {
        if (issuer == null) return;
        if (kind.equals("release")) {
            var old = bridges.remove(id);
            if (old != null) old.detach();
            return;
        }
        if (seq <= 0 || !(kind.equals("prepare") || kind.equals("call"))) return;
        var binding = bridges.get(id);
        if (binding == null) {
            if (id <= highest - MAX_BRIDGES || !recent.add(id)) {
                reject(id, seq, "REAPPLY");
                return;
            }
            highest = Math.max(highest, id);
            recent.removeIf(n -> n <= highest - MAX_BRIDGES);
            if (bridges.size() >= MAX_BRIDGES) { reject(id, seq, "BUSY"); return; }
            var issued = issuer.getHandle(field(data, "handle", String.class), optional(data, "request"));
            var selected = issued.getBridges().get(field(data, "operation", String.class));
            if (selected == null) { reject(id, seq, "FORBIDDEN"); return; }
            binding = new Binding(selected);
            bridges.put(id, binding);
            if (selected instanceof GuardedBridge<?> guarded)
                guarded.onDirty(() -> main.execute(() -> {
                    var current = bridges.get(id);
                    if (live() && current != null && current.bridge == selected) send(message("dirty", id, 0));
                }));
        }
        if (!binding.valid()) { reject(id, seq, "REAPPLY"); return; }
        if (seq <= binding.last - MAX_PENDING || !binding.seen.add(seq)) {
            if (binding.replySeq == seq && binding.reply != null) send(binding.reply);
            return;
        }
        binding.last = Math.max(binding.last, seq);
        long cutoff = binding.last - MAX_PENDING;
        binding.seen.removeIf(n -> n <= cutoff);
        if (pending >= MAX_PENDING) { reject(id, seq, "BUSY"); return; }
        invoke(binding, id, seq, kind, data);
    }

    private void invoke(Binding binding, long id, long seq, String kind, DataObject data) {
        long version = epoch;
        pending++;
        CompletionStage<DataObject> stage;
        try {
            if (kind.equals("prepare")) {
                stage = binding.bridge.prepare().thenApply(ignored -> new org.blackhuhu.commandsystem.util.data_object.DataObject());
            } else {
                var input = optional(data, "input");
                if (binding.bridge instanceof GuardedBridge<?> guarded) {
                    var change = new AccountTable.ConnectionChange(() -> live() && version == epoch,
                            () -> main.execute(() -> { if (version == epoch) bind(id, seq); }));
                    stage = guarded.call(input, change);
                } else stage = binding.bridge.call(input);
            }
        } catch (RuntimeException invalid) {
            stage = CompletableFuture.failedStage(invalid);
        }
        stage.whenComplete((answer, error) -> main.execute(() -> {
            if (!live() || version != epoch) return;
            pending--;
            if (bridges.get(id) != binding) return;
            if (!binding.valid()) { reject(id, seq, "REAPPLY"); return; }
            if (error != null || answer == null) { reject(id, seq, "CALL_FAILED"); return; }
            if (!BusinessData.valid(answer, true, ServerAccountManager.Lifecycle::accountId)) {
                reject(id, seq, "UNSUPPORTED_DATA");
                return;
            }
            var reply = message("result", id, seq);
            reply.put("result", answer);
            binding.replySeq = seq;
            binding.reply = reply;
            if (!send(reply)) {
                binding.reply = null;
                reject(id, seq, "UNSUPPORTED_DATA");
            }
        }));
    }

    private void reject(long id, long seq, String code) {
        var reply = message("result", id, seq);
        reply.put("result", IssuedHandle.error(code));
        send(reply);
    }

    @Override public void tick() {
        super.tick();
        if (terrain != null && live()) terrain.tick();
    }

    @Override public void close() {
        if (closed) return;
        super.close();
        reset();
        issuer = null;
        ServerAccountManager.Lifecycle.disconnect(player);
    }
}
