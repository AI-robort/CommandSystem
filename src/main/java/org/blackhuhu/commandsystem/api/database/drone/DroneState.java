package org.blackhuhu.commandsystem.api.database.drone;

import net.minecraft.world.phys.Vec3;
import org.blackhuhu.commandsystem.api.dashboard.drone.DroneView;
import org.blackhuhu.commandsystem.api.module.Module;

import java.util.Optional;
import java.util.UUID;

/**
 * 客户端无人机的内存数据库。仅存放当前世界、账号和控制包绑定内的纯值，
 * 不持有 Entity、Screen、GuiVM 或服务端地形，不建目录、不写存档。
 * 后端在客户端主线程上提交完整快照，其他读取方只能取得不可变数据。
 */
public interface DroneState extends Module {
    String KEY = DroneView.KEY;

    /**
     * @param id 本次无人机绑定身份，切回玩家再恢复时保持不变
     * @param packKey 服务端确认的正式选包键
     * @param pose 实际显示的眼部位置和朝向
     * @param target 当前移动目标，静止或待机时等于实际位置
     * @param viewHeight 正交视野的垂直跨度，单位为方块
     */
    record Snapshot(UUID id, String packKey, DroneView.Pose pose, Vec3 target, double viewHeight) {}

    /** 首次成功进入前或绑定失效后为空，待机时仍然可读。 */
    Optional<Snapshot> current();

    /** 绑定初始快照。已有未释放的绑定时抛出 IllegalStateException。 */
    void open(Snapshot initial);

    /** 仅在身份和包键都匹配时替换，迟到的旧写入返回 false。 */
    boolean update(Snapshot next);

    /** 仅清除对应绑定，重复释放或已换绑时无副作用。 */
    void clear(UUID id);
}
