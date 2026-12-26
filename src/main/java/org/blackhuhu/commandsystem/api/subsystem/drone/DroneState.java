package org.blackhuhu.commandsystem.api.subsystem.drone;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.ApiStatus;

import java.util.Optional;

/** 本地 player 表中的运行时姿态，随连接和绑定失效，不参与存档与网络同步。 */
@ApiStatus.Internal
public interface DroneState {
    /** 仅同一玩家实例、维度和账号绑定可以恢复。 */
    Optional<Vec3> last(Player player, long generation);

    /** 只记录已到达的位置，未完成的移动计划留在本次会话。 */
    void arrive(Player player, long generation, Vec3 position);

    /** 复用本次连接和绑定内实际到达的位置与角度。 */
    Optional<DroneView.Pose> lastPose(Player player, long generation);

    /** 一次发布完整姿态。尚未完成的移动与旋转目标不进入快照。 */
    void publish(Player player, long generation, DroneView.Pose pose);
}
