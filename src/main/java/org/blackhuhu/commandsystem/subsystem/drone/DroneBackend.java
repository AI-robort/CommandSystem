package org.blackhuhu.commandsystem.subsystem.drone;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.Connection;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderGuiLayerEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.network.PacketDistributor;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.backend.CommandFrame;
import org.blackhuhu.commandsystem.api.subsystem.chunk.ChunkInfo;
import org.blackhuhu.commandsystem.api.subsystem.drone.DroneState;
import org.blackhuhu.commandsystem.api.subsystem.drone.DroneView;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterBackend;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterCommand;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterCommand.Caller;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.chunk.TerrainFrame;
import org.blackhuhu.commandsystem.database.drone.DroneStorage;
import org.blackhuhu.commandsystem.dashboard.drone.DroneCamera;
import org.blackhuhu.commandsystem.dashboard.drone.DroneScreen;
import org.blackhuhu.commandsystem.event.data_base.DatabaseConnections;
import org.blackhuhu.commandsystem.register_list.DroneKeyRegister;
import org.blackhuhu.commandsystem.register_list.DronePayloadRegister.Action;
import org.blackhuhu.commandsystem.register_list.DronePayloadRegister.Intent;
import org.blackhuhu.commandsystem.register_list.DronePayloadRegister.Reply;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;

import java.util.ArrayList;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Predicate;

import static org.blackhuhu.commandsystem.backend.command.CommandResults.error;
import static org.blackhuhu.commandsystem.backend.command.CommandResults.reject;

/** 本端玩家的一次观察。两端的中心区域就绪后才接管相机并打开透明操作屏。 */
@ApiStatus.Internal
@Version("1.0")
@RegisterBackend(key = DroneView.KEY, side = Side.CLIENT)
@EventBusSubscriber(modid = Commandsystem.MODID, value = Dist.CLIENT)
public final class DroneBackend implements DroneView {
    private static final int TIMEOUT = 400;
    private static long sequence;
    // 只有活动模块接收事件，登录和查询注册表都不实例化后端。
    private static DroneBackend attached;
    private volatile Flight flight;

    @Override public void init(DataObject data) {}
    @Override public Phase phase() {
        var current = flight;
        return current == null || !current.valid() ? Phase.OFF : current.phase;
    }

    @Override public Optional<Pose> pose() {
        return phase() == Phase.ACTIVE ? Optional.of(flight.pose()) : Optional.empty();
    }

    @Override public Optional<Vec3> position() { return pose().map(Pose::position); }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public boolean release(String key) { return false; }

    @Override public void saveOnRelease() {
        var old = flight;
        if (old != null) Minecraft.getInstance().execute(() -> {
            if (flight == old) old.abort("CANCELLED");
        });
    }

    private static boolean player(CommandFrame frame, Minecraft game) {
        return game != null && game.player != null && frame.getIdentity() instanceof CallIdentity.PlayerIdentity identity
                && game.player.getUUID().equals(identity.playerUuid());
    }

    @RegisterCommand(template = ENTER, side = Side.CLIENT, caller = Caller.PLAYER)
    private CompletionStage<DataObject> enter(CommandFrame frame, DataObject args) {
        var game = Minecraft.getInstance();
        if (!player(frame, game)) return reject("FORBIDDEN");
        if (flight != null && !flight.valid()) flight.abort("REAPPLY");
        if (flight != null) return flight.phase == Phase.CLOSING ? reject("CLOSING") : flight.result();
        if (game.level == null || !game.player.isAlive() || game.player.isRemoved()) return reject("PLAYER_UNAVAILABLE");
        var connection = game.player.connection.getConnection();
        long generation = DatabaseConnections.Client.generation(connection);
        if (generation == 0) return reject("DISCONNECTED");
        var next = new Flight(game.player, connection, generation);
        flight = next;
        attached = this;
        return next.result();
    }

    private CompletionStage<DataObject> control(CommandFrame frame, Predicate<Flight> operation) {
        if (!player(frame, Minecraft.getInstance())) return reject("FORBIDDEN");
        var current = flight;
        if (current == null || current.phase != Phase.ACTIVE) return reject("NOT_ACTIVE");
        if (!current.valid()) {
            current.abort("REAPPLY");
            return reject("REAPPLY");
        }
        if (!operation.test(current)) return reject("INVALID_ARGUMENT");
        return CompletableFuture.completedStage(new org.blackhuhu.commandsystem.util.data_object.DataObject(
                Map.of("accepted", true, "id", current.id)));
    }

    @RegisterCommand(template = MOVE, side = Side.CLIENT, caller = Caller.PLAYER)
    private CompletionStage<DataObject> move(CommandFrame frame, DataObject args) {
        return control(frame, current -> {
            var delta = new Vec3(args.get("dx").orElseThrow().toJava(Double.class),
                    args.get("dy").orElseThrow().toJava(Double.class), args.get("dz").orElseThrow().toJava(Double.class));
            return current.motion.move(current.world, current.reached, delta, args.get("millis").orElseThrow().toJava(Long.class));
        });
    }

    @RegisterCommand(template = ROTATE, side = Side.CLIENT, caller = Caller.PLAYER)
    private CompletionStage<DataObject> rotate(CommandFrame frame, DataObject args) {
        return control(frame, current -> current.turn(true, args, 0));
    }

    @RegisterCommand(template = ROTATE + " <millis:long>", side = Side.CLIENT, caller = Caller.PLAYER)
    private CompletionStage<DataObject> rotateOverTime(CommandFrame frame, DataObject args) {
        return timedTurn(frame, args, true);
    }

    @RegisterCommand(template = LOOK, side = Side.CLIENT, caller = Caller.PLAYER)
    private CompletionStage<DataObject> look(CommandFrame frame, DataObject args) {
        return control(frame, current -> current.turn(false, args, 0));
    }

    @RegisterCommand(template = LOOK + " <millis:long>", side = Side.CLIENT, caller = Caller.PLAYER)
    private CompletionStage<DataObject> lookOverTime(CommandFrame frame, DataObject args) {
        return timedTurn(frame, args, false);
    }

    private CompletionStage<DataObject> timedTurn(CommandFrame frame, DataObject args, boolean relative) {
        long millis = args.get("millis").orElseThrow().toJava(Long.class);
        return control(frame, current -> millis > 0 && current.turn(relative, args, millis));
    }

    @RegisterCommand(template = EXIT, side = Side.CLIENT, caller = Caller.PLAYER)
    private CompletionStage<DataObject> exit(CommandFrame frame, DataObject args) {
        if (!player(frame, Minecraft.getInstance())) return reject("FORBIDDEN");
        var current = flight;
        if (current == null) return CompletableFuture.completedStage(off());
        if (current.phase != Phase.CLOSING) {
            current.phase = Phase.CLOSING;
            current.age = 0;
            current.closeCamera();
            current.entered.complete(error("CANCELLED"));
            if (current.memory == null) current.finish("CLOSED");
            else if (!current.send(Action.CLOSE)) current.finish("DISCONNECTED");
        }
        return current.exited.thenApply(DataObject::copy);
    }

    private static DataObject off() {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("active", false));
    }

    @SubscribeEvent
    private static void tick(ClientTickEvent.Post event) {
        if (DroneKeyRegister.clicked(Minecraft.getInstance())) DroneScreen.command(attached == null ? ENTER : EXIT);
        var owner = attached;
        if (owner == null || owner.flight == null) return;
        var current = owner.flight;
        current.tick();
        if (current.camera != null && current.phase == Phase.ACTIVE) {
            var frame = current.capture(current.reached);
            if (!current.camera.update(current.pose(), frame)) current.abort("CAMERA_LOST");
            else if (current.phase == Phase.ACTIVE) {
                current.syncView();
                if (current.camera != null) current.camera.drive(current.pose(), current.motion.idle());
            }
        }
    }

    @SubscribeEvent
    private static void beforeRender(RenderFrameEvent.Pre event) {
        // 换绑和世界切换可能发生在两个游戏刻之间。不能再绘制上一绑定的区块。
        var current = attached == null ? null : attached.flight;
        if (current != null && current.camera != null && (!current.valid() || DroneCamera.active() != current.camera))
            current.abort("REAPPLY");
    }

    @SubscribeEvent
    private static void hideCrosshair(RenderGuiLayerEvent.Pre event) {
        if (event.getName().equals(VanillaGuiLayers.CROSSHAIR) && DroneCamera.active() != null)
            event.setCanceled(true);
    }

    @SubscribeEvent
    private static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        DroneKeyRegister.release();
        var old = attached == null ? null : attached.flight;
        if (old != null && (event.getConnection() == null || event.getConnection() == old.connection))
            old.finish("DISCONNECTED");
    }

    public static void receive(Connection source, Reply reply) {
        var current = attached == null ? null : attached.flight;
        if (current == null || current.connection != source || current.id != reply.id()
                || reply.generation() != current.generation) return;
        if (!current.valid()) current.abort("REAPPLY");
        else if (!reply.code().equals("READY")) current.finish(reply.code());
        else if (current.phase == Phase.PREPARING && current.step == reply.step()) {
            if (!reply.dimension().equals(current.world.dimension().location())) current.abort("REAPPLY");
            else current.ready = reply;
        }
    }

    private final class Flight {
        final long id = ++sequence;
        final LocalPlayer player;
        final Level world;
        final Connection connection;
        final long generation;
        final CompletableFuture<DataObject> entered = new CompletableFuture<>();
        final CompletableFuture<DataObject> exited = new CompletableFuture<>();
        final CompletableFuture<DroneState> loading = DroneStorage.position().toCompletableFuture();
        final CompletableFuture<TerrainFrame.Source> source = TerrainFrame.open().toCompletableFuture();
        final DroneMotion motion = new DroneMotion();
        final DroneRotation rotation = new DroneRotation();
        DroneState memory;
        Vec3 reached, launch;
        ChunkPos submittedCenter;
        Phase phase = Phase.PREPARING;
        int age, step;
        Reply ready;
        DataHandle terrain;
        DroneCamera camera;
        CompletableFuture<Boolean> check;

        Flight(LocalPlayer player, Connection connection, long generation) {
            this.player = player;
            world = player.level();
            this.connection = connection;
            this.generation = generation;
        }

        CompletionStage<DataObject> result() {
            if (phase == Phase.ACTIVE) return CompletableFuture.completedStage(snapshot());
            return entered.thenApply(DataObject::copy);
        }

        Pose pose() { return rotation.pose(reached); }

        boolean turn(boolean relative, DataObject args, long millis) {
            double yaw = args.get("yaw").orElseThrow().toJava(Double.class);
            double pitch = args.get("pitch").orElseThrow().toJava(Double.class);
            if (!rotation.turn(relative, yaw, pitch, millis, System.nanoTime())) return false;
            if (millis == 0) memory.publish(player, generation, pose());
            return true;
        }

        DataObject snapshot() {
            var area = DroneMotion.chunk(reached);
            var current = pose();
            return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of(
                    "active", true, "id", id, "dimension", world.dimension().location().toString(),
                    "chunkX", (long) area.x, "chunkZ", (long) area.z, "x", reached.x, "y", reached.y, "z", reached.z,
                    "yaw", current.yaw(), "pitch", current.pitch()));
        }

        boolean valid() {
            var game = Minecraft.getInstance();
            return game.player == player && game.level == world && player.isAlive() && !player.isRemoved()
                    && DatabaseConnections.Client.generation(connection) == generation;
        }

        boolean send(Action action) { return send(action, 0, 0); }

        boolean send(Action action, int dx, int dz) {
            var listener = Minecraft.getInstance().getConnection();
            if (listener == null || listener.getConnection() != connection
                    || DatabaseConnections.Client.generation(connection) != generation) return false;
            PacketDistributor.sendToServer(new Intent(generation, id, step, action, dx, dz));
            return true;
        }

        void tick() {
            if (!valid()) { abort("REAPPLY"); return; }
            if (++age >= TIMEOUT && phase != Phase.ACTIVE) { abort("TIMEOUT"); return; }
            if (phase == Phase.CLOSING) return;
            if (memory == null) {
                if (!loading.isDone()) return;
                if (loading.isCompletedExceptionally()) { finish("LOAD_FAILED"); return; }
                memory = loading.getNow(null);
                var saved = memory.lastPose(player, generation);
                saved.ifPresent(rotation::restore);
                launch = saved.map(Pose::position).orElseGet(() -> DroneArea.initial(player));
                var action = saved.isPresent() ? Action.RESUME : Action.OPEN;
                if (!send(action)) finish("DISCONNECTED");
                return;
            }
            if (age % 40 == 0 && !send(Action.KEEP)) {
                finish("DISCONNECTED");
                return;
            }
            if (phase == Phase.ACTIVE) {
                advance();
                return;
            }
            if (ready == null) return;
            if (check == null) check = localChunks();
            if (!check.isDone()) return;
            if (check.isCompletedExceptionally()) { abort("TERRAIN_UNAVAILABLE"); return; }
            if (!check.getNow(false)) { check = null; return; }
            if (!DroneMotion.chunk(launch).equals(ready.center())) {
                // 首次进入期间玩家可能走过区块边界。只接受服务端已确认的本体位置。
                launch = DroneArea.initial(player);
                if (!DroneMotion.chunk(launch).equals(ready.center())) { abort("PLAYER_MOVED"); return; }
            }
            var game = Minecraft.getInstance();
            if (game.screen != null || game.getOverlay() != null || !source.isDone()) return;
            if (source.isCompletedExceptionally()) { abort("TERRAIN_UNAVAILABLE"); return; }
            var frame = capture(launch);
            if (frame == null) { abort("REAPPLY"); return; }
            camera = new DroneCamera(game.level, rotation.pose(launch), frame);
            if (!camera.open()) { abort("CAMERA_UNAVAILABLE"); return; }
            if (!send(Action.ARRIVED)) { finish("DISCONNECTED"); return; }
            submittedCenter = ready.center();
            arrive(launch);
            launch = null;
            ready = null;
            check = null;
            age = 0;
            phase = Phase.ACTIVE;
            if (!entered.isDone()) entered.complete(snapshot());
        }

        /** 只在越过区块边界时发送相邻步进，转向、升降和网格完成都不触发订阅。 */
        void advance() {
            if (rotation.advance(System.nanoTime())) memory.publish(player, generation, pose());
            var next = motion.next(reached);
            if (next != null) arrive(next);
        }

        void syncView() {
            var to = DroneMotion.chunk(reached);
            if (to.equals(submittedCenter)) return;
            step++;
            if (!send(Action.FOCUS, to.x - submittedCenter.x, to.z - submittedCenter.z)) finish("DISCONNECTED");
            submittedCenter = to;
        }

        void arrive(Vec3 position) {
            reached = position;
            motion.arrived(reached);
            memory.publish(player, generation, pose());
        }

        TerrainFrame capture(Vec3 position) {
            return source.getNow(null).capture(world, DroneMotion.chunk(position), Minecraft.getInstance().options.getEffectiveRenderDistance());
        }

        void closeCamera() {
            if (camera == null) return;
            camera.close();
            camera = null;
        }

        /** 首次进入核对实际收块。原版已有的列直接复用，缺少的列检查账号获准的只读句柄。 */
        CompletableFuture<Boolean> localChunks() {
            if (terrain == null) terrain = ClientManager.getInstance().call(ChunkInfo.HANDLE, null);
            var reads = new ArrayList<CompletableFuture<DataObject>>(9);
            for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                if (world.getChunkSource().getChunkNow(ready.center().x + dx, ready.center().z + dz) != null) continue;
                var query = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of(
                        "dimension", ready.dimension().toString(), "x", (long) ready.center().x + dx,
                        "z", (long) ready.center().z + dz));
                reads.add(terrain.get("read", query).toCompletableFuture());
            }
            return CompletableFuture.allOf(reads.toArray(CompletableFuture[]::new)).thenApply(unused ->
                    reads.stream().allMatch(read -> read.getNow(null).get("loaded")
                            .map(field -> field.toJava(Boolean.class)).orElse(false)));
        }

        void abort(String reason) {
            if (flight != this) return;
            if (memory != null) send(Action.CLOSE);
            finish(reason);
        }

        void finish(String reason) {
            if (flight != this) return;
            flight = null;
            if (attached == DroneBackend.this) attached = null;
            closeCamera();
            boolean closed = reason.equals("CLOSED");
            if (!entered.isDone()) entered.complete(error(closed ? "CANCELLED" : reason));
            if (phase == Phase.CLOSING) exited.complete(closed ? off() : error(reason));
        }
    }
}
