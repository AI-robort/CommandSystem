package org.blackhuhu.commandsystem.subsystem.database.construction;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.Tag;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static org.blackhuhu.commandsystem.subsystem.database.construction.ConstructionProtocol.*;

/** 服务端主线程维护的在建数据。由实际建造系统提交已确认的订单和可见性判定，客户端无写入口。 */
public final class ConstructionServer {
    private static final Logger LOGGER = LoggerFactory.getLogger(ConstructionServer.class);
    private final ServerDatabaseRegistryImpl database;
    private final DataObjectCodec codec;
    private final Map<UUID, Job> jobs = new LinkedHashMap<>();

    public record Observer(UUID player, UUID account, ResourceKey<Level> dimension, Vec3 position) {}

    public record Order(UUID jobId, UUID ownerAccount, ResourceKey<Level> dimension,
                        BlockPos origin, Rotation rotation, List<AABB> occupied) {
        public Order {
            Objects.requireNonNull(jobId);
            Objects.requireNonNull(ownerAccount);
            Objects.requireNonNull(dimension);
            Objects.requireNonNull(rotation);
            origin = origin.immutable();
            occupied = List.copyOf(occupied);
            if (occupied.isEmpty() || occupied.size() > MAX_BOXES) {
                throw new IllegalArgumentException("工地信息不完整");
            }
            occupied.forEach(ConstructionProtocol::checked);
        }
    }

    private record Job(Order order, Predicate<Observer> allowed) {
        boolean visible(Observer observer) {
            if (!order.dimension.equals(observer.dimension)) return false;
            try {
                return allowed.test(observer);
            } catch (RuntimeException failure) {
                LOGGER.warn("工地授权失败 {}", order.jobId, failure);
                return false;
            }
        }
    }

    public ConstructionServer(ServerDatabaseRegistryImpl database, DataObjectCodec codec) {
        this.database = database;
        this.codec = codec;
    }

    /** 授权函数按观察者当前账号、关系与位置逐次复核。 */
    public void confirm(Order order, Predicate<Observer> allowed) {
        Objects.requireNonNull(allowed);
        if (jobs.containsKey(order.jobId)) throw new IllegalArgumentException("重复的施工订单");
        database.storageByAccount(order.ownerAccount).orElseThrow();
        jobs.put(order.jobId, new Job(order, allowed));
    }

    /** 撤销和完工共用。 */
    public void remove(UUID id) { jobs.remove(id); }

    public Peer connect(UUID player, Consumer<DataObject> send) { return new Peer(player, send); }

    /** 每个实际连接独享一个投影，切号后重新发布。 */
    public final class Peer {
        private final UUID player;
        private final Consumer<DataObject> send;
        private final Map<UUID, Job> sent = new HashMap<>();
        private Tag tag;
        private long revision;

        private Peer(UUID player, Consumer<DataObject> send) {
            this.player = player;
            this.send = send;
        }

        /** 会话先同步绑定，再按当前可见性投影。 */
        public void tick(Tag announced, ResourceKey<Level> dimension, Vec3 position) {
            if (jobs.isEmpty() && sent.isEmpty()) return;
            Tag current = database.accountTag(player);
            // 主表可能在会话发出绑定后被其他线程切号，等待下一次会话同步。
            if (!Objects.equals(current, announced)) return;
            if (!Objects.equals(current, tag)) {
                sent.clear();
                tag = current;
            }
            if (tag == null) return;
            var observer = new Observer(player, tag.account(), dimension, position);
            var visible = new HashSet<UUID>();
            for (var job : jobs.values()) {
                if (!job.visible(observer)) continue;
                UUID id = job.order.jobId;
                visible.add(id);
                if (sent.get(id) != job) {
                    send.accept(site(codec, tag, job.order, ++revision));
                    sent.put(id, job);
                }
            }
            sent.keySet().removeIf(id -> {
                if (visible.contains(id)) return false;
                send.accept(message(codec, tag, REMOVE, id, ++revision).build());
                return true;
            });
        }
    }
}
