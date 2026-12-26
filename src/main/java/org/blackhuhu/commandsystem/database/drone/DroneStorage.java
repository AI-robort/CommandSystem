package org.blackhuhu.commandsystem.database.drone;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.subsystem.drone.DroneState;
import org.blackhuhu.commandsystem.api.subsystem.drone.DroneView;
import org.blackhuhu.commandsystem.api.subsystem.drone.DroneView.Pose;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;

import java.lang.ref.WeakReference;
import java.util.Optional;
import java.util.concurrent.CompletionStage;

/** 仅在本地 player 运行态保留最后到达的位置与朝向。不提交节点快照，不登记世界恢复任务。 */
@ApiStatus.Internal
@Version("1.0")
@RegisterDatabase(value = DroneView.KEY, side = Side.CLIENT)
public final class DroneStorage implements DataStorage {

    @Override public void load(DataNode node, DataObject initial) {
        node.putLocal("position", new Position());
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank() || !type.isInterface()) throw new IllegalArgumentException("需要有效键和接口");
        for (Class<?> other : required) if (!other.isInterface()) throw new IllegalArgumentException("需要接口");
        return false;
    }

    public static CompletionStage<DroneState> position() {
        return ClientManager.getInstance().getPlayerAccount().getDataNode(DroneView.KEY)
                .thenApply(node -> node.local("position").orElseThrow().toJava(DroneState.class));
    }

    /** 只有客户端游戏线程推进。弱引用避免后台位置延长旧玩家或世界的寿命。 */
    private static final class Position implements DroneState {
        private WeakReference<Player> owner = new WeakReference<>(null);
        private ResourceKey<Level> dimension;
        private long binding;
        private Pose reached;

        @Override public Optional<Vec3> last(Player player, long generation) {
            return lastPose(player, generation).map(Pose::position);
        }

        @Override public Optional<Pose> lastPose(Player player, long generation) {
            return owner.get() == player && dimension == player.level().dimension() && binding == generation
                    ? Optional.ofNullable(reached) : Optional.empty();
        }

        @Override public void arrive(Player player, long generation, Vec3 next) {
            var previous = lastPose(player, generation);
            publish(player, generation, previous.map(pose -> new Pose(next, pose.yaw(), pose.pitch()))
                    .orElseGet(() -> new Pose(next, Pose.INITIAL_YAW, Pose.INITIAL_PITCH)));
        }

        @Override public void publish(Player player, long generation, Pose next) {
            if (owner.get() != player) owner = new WeakReference<>(player);
            dimension = player.level().dimension();
            binding = generation;
            reached = next;
        }
    }
}
