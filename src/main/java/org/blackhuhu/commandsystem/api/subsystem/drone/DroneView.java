package org.blackhuhu.commandsystem.api.subsystem.drone;

import net.minecraft.world.phys.Vec3;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.BackendMethod;
import org.jetbrains.annotations.ApiStatus;

import java.util.Optional;

/** 客户端无人机后端的运行视图。只在客户端主线程读取，操作沿用玩家指令和 Lua command.exec。 */
@ApiStatus.Internal
public interface DroneView extends BackendMethod {
    String KEY = "drone";
    String ENTER = "drone enter";
    String EXIT = "drone exit";
    String MOVE = "drone move <dx:double> <dy:double> <dz:double> <millis:long>";
    /** 按目标朝向累加角度，可在末尾附加正毫秒数。 */
    String ROTATE = "drone rotate <yaw:double> <pitch:double>";
    /** 指定绝对朝向，带时长时偏航沿短弧旋转。 */
    String LOOK = "drone look <yaw:double> <pitch:double>";

    /** 客户端已到达的姿态。偏航按 [0, 360) 表示，正俯角朝下，范围为 20° 到 90°。 */
    record Pose(Vec3 position, double yaw, double pitch) {
        public static final double INITIAL_YAW = 180;
        public static final double INITIAL_PITCH = 25;
        public static final double MIN_PITCH = 20;
        public static final double MAX_PITCH = 90;
    }

    enum Phase { OFF, PREPARING, ACTIVE, CLOSING }

    Phase phase();

    /** 位置与朝向取自同一时刻。只在激活期间可用。 */
    Optional<Pose> pose();

    /** 当前实际到达的位置。未激活时为空，飞行中的区块同步不阻塞位置推进。 */
    Optional<Vec3> position();
}
