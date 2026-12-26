package org.blackhuhu.commandsystem.subsystem.drone;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.network.PacketDistributor;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.backend.ServerBackend;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.event.data_base.DatabaseConnections;
import org.blackhuhu.commandsystem.register_list.DronePayloadRegister.Action;
import org.blackhuhu.commandsystem.register_list.DronePayloadRegister.Intent;
import org.blackhuhu.commandsystem.register_list.DronePayloadRegister.Reply;
import org.blackhuhu.commandsystem.subsystem.control_pack.ControlPack;
import org.jetbrains.annotations.ApiStatus;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** 一名玩家的一次观察。服务端主线程核验来源，所有区块管理都走现有系统指令。 */
@ApiStatus.Internal
public final class DroneObservation {
    private enum Stage { NEW, SELECTING, REQUESTING, CHECKING, ACTIVE, RELEASING }
    private static final CallIdentity.SystemIdentity SYSTEM = new CallIdentity.SystemIdentity() {};
    private static final System.Logger LOG = System.getLogger(DroneObservation.class.getName());

    private final ServerPlayer player;
    private final ServerLevel level;
    private final Connection connection;
    private final long generation;
    private final long id;
    private final String key;
    private final ChunkPos resume;
    private final Consumer<ChunkPos> arrived;
    private UUID account;
    private ChunkPos center;
    private ChunkTrackingView body, window;
    private ChunkPos submittedCenter;
    private Stage stage = Stage.NEW;
    private CompletableFuture<DataObject> work;
    private int age, silent, retry, step;
    private boolean confirmed;
    private String closing;
    private boolean claimed;

    public DroneObservation(ServerPlayer player, Connection connection, Intent open, ChunkPos resume,
                            Consumer<ChunkPos> arrived) {
        this.player = player;
        this.level = player.serverLevel();
        this.connection = connection;
        generation = open.generation();
        id = open.id();
        this.resume = resume;
        this.arrived = arrived;
        // 账号表已经隔离不同账号。来源键在重进时稳定，同账号的其他玩家有各自的来源。
        key = "drone/" + player.getUUID();
        center = player.chunkPosition();
    }

    public boolean accepts(Connection source, Intent intent) {
        return connection == source && intent.generation() == generation && intent.id() == id;
    }

    public void receive(Intent intent) {
        if (intent.action() == Action.CLOSE) {
            close("CLOSED");
            return;
        }
        if (closing != null) return;
        if (intent.action() == Action.FOCUS) {
            if (stage != Stage.ACTIVE || !confirmed || intent.step() != step + 1) return;
            int dx = intent.dx(), dz = intent.dz();
            if (Math.abs(dx) > 1 || Math.abs(dz) > 1 || dx == 0 && dz == 0) return;
            var next = new ChunkPos(center.x + dx, center.z + dz);
            // 只允许走到上次已批准的范围，实际发块和网格编译可在到达之后继续。
            if (!ChunkPos.rangeClosed(next, 1).allMatch(pos -> window.contains(pos) && level.getWorldBorder().isWithinBounds(pos))) {
                close("INVALID_AREA");
                return;
            }
            center = next;
            arrived.accept(center);
            step++;
            age = silent = 0;
        } else if (intent.step() == step) {
            silent = 0;
            if (intent.action() == Action.ARRIVED && stage == Stage.ACTIVE && !confirmed) {
                confirmed = true;
                arrived.accept(center);
            }
        }
    }

    public void close(String reason) {
        if (closing == null) closing = reason;
    }

    private boolean bound() {
        return connection.isConnected() && player.connection.getConnection() == connection
                && DatabaseConnections.generation(connection) == generation;
    }

    /** 只有 tick 调用后端。收包回调只接受意图，不把玩家指令的子帧改为系统身份。 */
    public boolean tick() {
        if (closing == null) {
            if (!bound() || player.server.getPlayerList().getPlayer(player.getUUID()) != player) close("REAPPLY");
            else if (!player.isAlive() || player.isRemoved() || player.serverLevel() != level
                    || player.isChangingDimension()) close("PLAYER_UNAVAILABLE");
            else if (++silent > 200 || stage != Stage.ACTIVE && ++age > 400) close("TIMEOUT");
        }
        // 正在申请时必须先等该次提交落定，再释放原账号上的同一来源。
        if (work != null && !work.isDone()) return false;
        try {
            var data = work == null ? null : work.getNow(null);
            work = null;
            String failure = data == null ? null : data.get("errorCode").map(v -> v.toJava(String.class)).orElse(null);
            if (stage == Stage.RELEASING) {
                if ("REAPPLY".equals(failure)) return release();
                if (failure != null && !failure.equals("NO_ACCOUNT")) closing = failure;
                return finish();
            }
            if (failure != null) close(failure);
            if (closing != null) return release();
            switch (stage) {
                case NEW -> select();
                case SELECTING -> {
                    if (data.get(ControlPack.SELECTION).isEmpty()) {
                        close("PACK_REQUIRED");
                        return finish();
                    }
                    // 新连接始终从玩家身边开始。在本连接中只恢复最后一次已确认的观察范围。
                    center = resume == null ? DroneMotion.chunk(DroneArea.initial(player)) : resume;
                    request(Stage.REQUESTING);
                }
                case REQUESTING -> {
                    if (changed()) request(Stage.REQUESTING);
                    else if (ChunkPos.rangeClosed(center, 1).allMatch(body::contains)) ready();
                    else {
                        stage = Stage.CHECKING;
                        work = command("status", source());
                    }
                }
                case CHECKING -> {
                    if (changed()) { request(Stage.REQUESTING); return false; }
                    if (data != null) {
                        if (!data.get("active").orElseThrow().toJava(Boolean.class)) {
                            close("SOURCE_CLOSED");
                            return release();
                        }
                        if (centerReady(data, "ready") && centerReady(data, "sent")) {
                            ready();
                            return false;
                        }
                        retry = 3;
                    }
                    if (--retry <= 0) work = command("status", source());
                }
                case ACTIVE -> {
                    if (changed()) request(Stage.ACTIVE);
                }
                case RELEASING -> throw new IllegalStateException("已在回收观察");
            }
            return false;
        } catch (NoSuchElementException missing) {
            close(account == null ? "NO_ACCOUNT" : "INVALID_RESULT");
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "无人机观察失败 " + key, failure);
            close("OBSERVATION_FAILED");
        }
        work = null;
        return stage == Stage.RELEASING ? finish() : release();
    }

    private void select() {
        var manager = ServerAccountManager.getInstance();
        CallIdentity.PlayerIdentity identity = player::getUUID;
        account = manager.getAccountUuid(identity);
        stage = Stage.SELECTING;
        work = manager.call(identity, ControlPack.KEY, null).get("current", null).toCompletableFuture();
    }

    private void ready() {
        stage = Stage.ACTIVE;
        reply("READY");
    }

    /** 原版跟踪范围包含玩家中心和实际视距。玩家移走、调整设置或服务端限距时也会变化。 */
    private boolean changed() {
        return !center.equals(submittedCenter) || !player.getChunkTrackingView().equals(body);
    }

    private boolean centerReady(DataObject data, String field) {
        int mask = 0;
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++)
            if (body.contains(center.x + dx, center.z + dz)) mask |= 1 << ((dz + 1) * 3 + dx + 1);
        for (var value : data.get(field).orElseThrow().toJava(List.class)) {
            var entry = ((ValueContainer) value).toJava(DataObject.class);
            int dx = entry.get("x").orElseThrow().toJava(Long.class).intValue() - center.x;
            int dz = entry.get("z").orElseThrow().toJava(Long.class).intValue() - center.z;
            if (Math.abs(dx) <= 1 && Math.abs(dz) <= 1) mask |= 1 << ((dz + 1) * 3 + dx + 1);
            if (mask == 0x1ff) return true;
        }
        return false;
    }

    private void request(Stage next) {
        // 换绑通知可能正从另一个线程投递。在签发玩家请求前再次确认原账号。
        if (!account.equals(ServerAccountManager.getInstance().getAccountUuid(player::getUUID))) {
            close("REAPPLY");
            return;
        }
        body = player.getChunkTrackingView();
        window = DroneArea.drone(player, center);
        if (!ChunkPos.rangeClosed(center, 1).allMatch(level.getWorldBorder()::isWithinBounds)) {
            close("INVALID_AREA");
            return;
        }
        submittedCenter = center;
        stage = next;
        var columns = DroneArea.missing(player, center, window);
        // 完全重叠同样提交空列表。保留原键，清除该来源上次的票据和远端副本。
        var data = new JsonObject();
        data.addProperty("player", player.getUUID().toString());
        data.addProperty("key", key);
        data.addProperty("dimension", level.dimension().location().toString());
        var chunks = new JsonArray();
        for (var pos : columns) {
            var point = new JsonObject();
            point.addProperty("x", pos.x);
            point.addProperty("z", pos.z);
            chunks.add(point);
        }
        data.add("chunks", chunks);
        data.addProperty("force", true);
        data.addProperty("level", "FULL");
        data.addProperty("visible", true);
        data.addProperty("sync", true);
        claimed = true;
        work = command("request", data);
    }

    /** 切号后玩家已指向新表。查询和回收必须使用进入时由服务端确定的原账号。 */
    private JsonObject source() {
        var data = new JsonObject();
        data.addProperty("account", account.toString());
        data.addProperty("key", key);
        return data;
    }

    private static CompletableFuture<DataObject> command(String operation, JsonObject data) {
        return ServerBackend.getInstance().function(SYSTEM, "chunk " + operation + " " + data).toCompletableFuture();
    }

    private boolean release() {
        if (!claimed) return finish();
        stage = Stage.RELEASING;
        work = command("release", source());
        return false;
    }

    private boolean finish() {
        reply(closing);
        return true;
    }

    private void reply(String code) {
        if (bound()) PacketDistributor.sendToPlayer(player,
                new Reply(generation, id, step, code, level.dimension().location(), center));
    }
}
