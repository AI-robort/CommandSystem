package org.blackhuhu.commandsystem.subsystem.backend.drone;

import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.dashboard.drone.DroneView;
import org.blackhuhu.commandsystem.api.database.FileRoot;
import org.blackhuhu.commandsystem.api.database.drone.DroneState.Snapshot;
import org.blackhuhu.commandsystem.api.database.drone.DroneState;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.dashboard.drone.DroneCamera;
import org.blackhuhu.commandsystem.dashboard.drone.DroneScreen;
import org.blackhuhu.commandsystem.dashboard.drone.DroneSignal;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.register_list.AutoRegistryHandler;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.Tag;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static org.blackhuhu.commandsystem.dashboard.drone.DroneSignal.Action.*;
import static org.blackhuhu.commandsystem.subsystem.database.FileSystemModule.filesOf;

/** 后端持有世界内的无人机实体。视角数据由数据库持有，每次进入只新建观察与页面。 */
public abstract class DroneBackend implements DroneView {
    private DroneCamera camera;
    private Binding binding;
    private Visit visit;
    private boolean listening;
    private LocalPlayer returning;

    /** 绑定跨越多次 V 切换。仅在世界、玩家、账号和正式选包仍相同时才能复用。 */
    private static final class Binding {
        final UUID id = UUID.randomUUID();
        final LocalPlayer player;
        final ClientLevel level;
        final Tag tag;
        final String pack;
        final FileRoot root;
        final Stamp stamp;
        final DroneState store;

        Binding(LocalPlayer player, Tag tag, String pack, FileRoot root, DroneState store) {
            this.player = player;
            this.level = (ClientLevel) player.level();
            this.tag = tag;
            this.pack = pack;
            this.root = root;
            this.stamp = root.stamp();
            this.store = store;
        }

        boolean valid(Minecraft game) {
            return player == game.player && level == game.level && player.isAlive() && !player.isRemoved()
                    && player.connection == game.getConnection() && player.connection.isAcceptingMessages()
                    && tag == DatabaseNetwork.client().accountTag() && stamp.same(root.stamp());
        }

        Optional<Snapshot> snapshot() {
            return store.current().filter(value -> id.equals(value.id()));
        }

        boolean inBounds(Vec3 point) {
            return point.y >= level.getMinBuildHeight() && point.y < level.getMaxBuildHeight() + 64
                    && level.getWorldBorder().isWithinBounds(point);
        }

        boolean loaded(Vec3 point) {
            var center = new ChunkPos(BlockPos.containing(point));
            var chunks = level.getChunkSource();
            for (int x = center.x - 1; x <= center.x + 1; x++)
                for (int z = center.z - 1; z <= center.z + 1; z++)
                    if (chunks.getChunk(x, z, ChunkStatus.FULL, false) == null) return false;
            return true;
        }
    }

    /** 观察编号每次切换都重建，旧区块回执不能唤醒已经关闭的页面。 */
    private static final class Visit {
        final UUID id = UUID.randomUUID();
        final CompletableFuture<Boolean> result = new CompletableFuture<>();
        final DroneMotion motion = new DroneMotion();
        final Binding owner;
        DroneScreen screen;
        DataObject keybindings;
        boolean ready;
        int age;
        Vec3 sent;

        Visit(Binding owner) { this.owner = owner; }

        void send(DroneSignal.Action action, Vec3 pos) {
            sent = pos;
            owner.player.connection.send(new DroneSignal(id, action, owner.tag.epoch(), owner.pack,
                    owner.level.dimension().location(), pos.x, pos.z));
        }
    }

    @Override public void init(DataObject data) {
        if (!listening) {
            NeoForge.EVENT_BUS.register(this);
            listening = true;
        }
        var game = Minecraft.getInstance();
        if (game.isSameThread()) prepareCamera(game);
    }

    private void prepareCamera(Minecraft game) {
        if (camera != null && camera.level() != game.level) {
            exit();
            camera = null;
        }
        if (camera == null && game.level != null && game.player != null) {
            camera = new DroneCamera(game.level, () -> snapshot().map(Snapshot::viewHeight).orElse(24.0));
        }
    }

    private Optional<Snapshot> snapshot() {
        return binding == null ? Optional.empty() : binding.snapshot();
    }

    @Override public Phase phase() {
        if (visit == null) return binding == null ? Phase.OFF : Phase.STANDBY;
        if (visit.screen == null) return Phase.PREPARING;
        return Minecraft.getInstance().screen == visit.screen ? Phase.ACTIVE : Phase.COVERED;
    }

    @Override public Optional<MainPage> mainPage() {
        return visit == null || visit.screen == null ? Optional.empty() : Optional.of(visit.screen.page());
    }

    protected boolean accepts(RenderContext owner) {
        return phase() == Phase.ACTIVE && valid(Minecraft.getInstance()) && owner.hasLayer(HtmlRegistry.KEY)
                && visit.screen.page().guiVmId() == owner.guiVmId();
    }

    private boolean valid(Minecraft game) {
        if (binding == null || !binding.valid(game)) return false;
        if (visit == null) return binding.snapshot().isPresent();
        if (visit.screen == null) return game.getCameraEntity() == game.player;
        return game.getCameraEntity() == camera && binding.snapshot().isPresent();
    }

    @Override public CompletionStage<Boolean> enter() {
        var game = Minecraft.getInstance();
        prepareCamera(game);
        if (binding != null && !valid(game)) exit();
        if (visit != null) return visit.result.minimalCompletionStage();
        if (game.player == null || game.level == null || !game.player.isAlive()
                || game.getCameraEntity() != game.player || !game.player.connection.hasChannel(DroneSignal.TYPE))
            return CompletableFuture.completedFuture(false);
        if (binding == null) {
            var db = DatabaseNetwork.client();
            var tag = db.accountTag();
            var pack = filesOf(db).get(ControlPack.KEY, ControlPack.class).flatMap(ControlPack::currentKey);
            if (tag == null || pack.isEmpty()) {
                game.player.displayClientMessage(Component.translatable("drone.commandsystem.select"), true);
                return CompletableFuture.completedFuture(false);
            }
            binding = new Binding(game.player, tag, pack.get(), db.fileRoot(ControlPack.KEY),
                    db.get(DroneState.KEY, DroneState.class).orElseThrow());
        }
        var next = new Visit(binding);
        visit = next;
        // 只核对公开清单，真正的文件网入口和订阅由 HTML 层唯一持有。
        binding.root.files().whenCompleteAsync((files, error) -> {
            if (visit != next) return;
            if (!valid(game)) { exit(); return; }
            if (error != null || !files.contains(PAGE.substring(ControlPack.KEY.length() + 1))) {
                game.player.displayClientMessage(Component.translatable("drone.commandsystem.missing"), true);
                standby();
                return;
            }
            var empty = AutoRegistryHandler.createDataObjects().builder().build();
            if (!files.contains(KEYBINDINGS.substring(ControlPack.KEY.length() + 1))) {
                observe(next, empty);
                return;
            }
            DatabaseNetwork.client().read(KEYBINDINGS, empty).whenCompleteAsync((table, failure) -> {
                if (visit != next) return;
                if (!valid(game)) { exit(); return; }
                if (failure != null) { invalidBindings(failure); return; }
                observe(next, table);
            }, game);
        }, game);
        return next.result.minimalCompletionStage();
    }

    private void observe(Visit next, DataObject keybindings) {
        next.keybindings = keybindings;
        // 服务端先校验真实玩家所在区块，再处理同一条连接上的恢复位置。
        next.send(OPEN, next.owner.player.position());
        snapshot().ifPresent(saved -> next.send(FOCUS, saved.pose().position()));
    }

    private void invalidBindings(Throwable failure) {
        LogUtils.getLogger().warn("无法装配按键表 {} {}", binding.pack, KEYBINDINGS, failure);
        binding.player.displayClientMessage(Component.translatable("drone.commandsystem.invalid_keys", KEYBINDINGS), true);
        standby();
    }

    protected void receive(DroneSignal signal) {
        if (visit == null || !visit.id.equals(signal.session())) return;
        if (signal.action() == CLOSE) standby();
        else if (signal.action() == READY) visit.ready = true;
    }

    /**
     * 发块窗口跟随远处相机时，ClientLevel.hasChunk 会对占位空区块返回 true。
     * 此时不能让玩家按脚下全是空气做本地预测。返回时等本体的真实区块到达再继续。
     */
    protected boolean missingGround(LocalPlayer player) {
        if (player != returning && (visit == null || visit.sent == null || visit.owner.player != player)) return false;
        var pos = player.chunkPosition();
        var chunks = ((ClientLevel) player.level()).getChunkSource();
        if (chunks.getChunk(pos.x, pos.z, ChunkStatus.FULL, false) == null) return true;
        returning = null;
        return false;
    }

    protected void tick() {
        var game = Minecraft.getInstance();
        if (!listening || !game.isRunning()) return;
        prepareCamera(game);
        if (binding != null && !valid(game)) { exit(); return; }
        var v = visit;
        if (v == null) return;
        v.age++;
        if (v.screen == null) {
            if (v.age > 600) { standby(); return; }
            if (v.sent != null && v.age % 20 == 0) v.send(FOCUS, v.sent);
            if (v.ready && game.screen == null && game.getOverlay() == null) activate(game, v);
            return;
        }
        if (game.screen == null && game.getOverlay() == null) game.setScreen(v.screen);
        var focus = v.motion.focus(camera.position());
        if (v.age % 20 == 0 || focus.x != v.sent.x || focus.z != v.sent.z) v.send(FOCUS, focus);
    }

    private void activate(Minecraft game, Visit v) {
        var saved = binding.snapshot();
        Pose pose = saved.map(Snapshot::pose).orElseGet(() -> {
            double rise = Math.min(26, game.options.getEffectiveRenderDistance() * 6);
            var position = binding.player.position().add(0, rise, rise / Math.tan(Math.toRadians(65)));
            return new Pose(position, 180, 65);
        });
        if (!binding.loaded(pose.position())) return;
        try {
            camera.place(pose);
            v.screen = DroneScreen.create(this, binding.pack, pose.position(), v.keybindings, () -> visit == v && valid(game));
            if (saved.isEmpty()) binding.store.open(new Snapshot(binding.id, binding.pack, pose, pose.position(), 24));
            game.setCameraEntity(camera);
            game.setScreen(v.screen);
            if (game.screen != v.screen || !valid(game)) { exit(); return; }
            game.levelRenderer.needsUpdate();
            v.result.complete(true);
        } catch (IllegalArgumentException invalid) {
            if (v.screen == null && !v.keybindings.values().isEmpty()) { invalidBindings(invalid); return; }
            v.result.completeExceptionally(invalid);
            exit();
        } catch (RuntimeException failure) {
            LogUtils.getLogger().error("无人机界面启动失败", failure);
            v.result.completeExceptionally(failure);
            exit();
        }
    }

    private void publish(Pose pose, Vec3 target, double height) {
        if (!binding.store.update(new Snapshot(binding.id, binding.pack, pose, target, height)))
            throw new IllegalStateException("无人机绑定已失效");
    }

    /** 区块未就绪时，显示和数据库都保留上次成功的姿态。 */
    protected void frame() {
        var v = visit;
        if (v == null || v.screen == null) return;
        if (!valid(Minecraft.getInstance())) { exit(); return; }
        var next = v.motion.advance(System.nanoTime(), phase() == Phase.ACTIVE, binding::loaded);
        if (next != null) {
            var previous = binding.snapshot().orElseThrow();
            var pose = new Pose(next, previous.pose().yaw(), previous.pose().pitch());
            publish(pose, previous.target(), previous.viewHeight());
            camera.place(pose);
        }
    }

    @Override public Optional<Pose> pose() { return snapshot().map(Snapshot::pose); }

    private static void validate(Vec3 vector) {
        if (!Double.isFinite(vector.x) || !Double.isFinite(vector.y) || !Double.isFinite(vector.z))
            throw new IllegalArgumentException("无人机坐标必须有限");
    }

    @Override public boolean tryPose(Pose pose) {
        validate(pose.position());
        if (!Float.isFinite(pose.yaw()) || !Float.isFinite(pose.pitch()) || pose.pitch() < 20 || pose.pitch() > 90)
            throw new IllegalArgumentException("无人机角度无效");
        if (phase() != Phase.ACTIVE || !binding.inBounds(pose.position()) || !binding.loaded(pose.position())) return false;
        visit.motion.cancel();
        publish(pose, pose.position(), binding.snapshot().orElseThrow().viewHeight());
        camera.place(pose);
        return true;
    }

    @Override public boolean moveBy(Vec3 delta, long millis) {
        validate(delta);
        if (millis <= 0) throw new IllegalArgumentException("平滑移动时长必须为正");
        if (phase() != Phase.ACTIVE) return false;
        return move(binding.snapshot().orElseThrow().target().add(delta), millis);
    }

    private boolean move(Vec3 goal, long duration) {
        if (!binding.inBounds(goal)) return false;
        var current = binding.snapshot().orElseThrow();
        publish(current.pose(), goal, current.viewHeight());
        visit.motion.begin(current.pose().position(), goal, duration, System.nanoTime());
        if (duration == 0) frame();
        return true;
    }

    @Override public boolean teleport(Vec3 position) {
        validate(position);
        return phase() == Phase.ACTIVE && move(position, 0);
    }

    @Override public boolean zoom(double steps) {
        if (!Double.isFinite(steps)) throw new IllegalArgumentException("缩放档数必须有限");
        if (phase() != Phase.ACTIVE) return false;
        var game = Minecraft.getInstance();
        var saved = binding.snapshot().orElseThrow();
        double limit = Math.min(128, game.options.getEffectiveRenderDistance() * 16.0);
        double height = Mth.clamp(saved.viewHeight() * Math.pow(1.18, -steps), 4, limit);
        if (saved.viewHeight() == height) return false;
        publish(saved.pose(), saved.target(), height);
        game.levelRenderer.needsUpdate();
        return true;
    }

    @Override public void standby() { stop(true); }
    @Override public void exit() { stop(false); }

    private void stop(boolean keepPose) {
        var v = visit;
        visit = null;
        if (binding == null) return;
        var saved = binding.snapshot();
        if (keepPose && saved.isPresent()) {
            var last = saved.get();
            publish(last.pose(), last.pose().position(), last.viewHeight());
        } else {
            binding.store.clear(binding.id);
            binding = null;
        }
        if (v == null) return;
        var game = Minecraft.getInstance();
        if (v.sent != null && v.owner.player == game.player) returning = game.player;
        try {
            if (v.sent != null && v.owner.player.connection == game.getConnection()
                    && v.owner.player.connection.isAcceptingMessages()) v.send(CLOSE, v.owner.player.position());
        } finally {
            if (game.getCameraEntity() == camera) {
                game.setCameraEntity(game.player);
                game.levelRenderer.needsUpdate();
            }
            if (v.screen != null) {
                v.screen.release();
                if (game.screen == v.screen && game.level != null && game.player != null) game.setScreen(null);
            }
            v.result.complete(false);
        }
    }

    protected void disconnect() {
        exit();
        camera = null;
        returning = null;
    }

    @Override public void saveOnRelease() {
        listening = false;
        NeoForge.EVENT_BUS.unregister(this);
        disconnect();
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... also) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... also) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
}
