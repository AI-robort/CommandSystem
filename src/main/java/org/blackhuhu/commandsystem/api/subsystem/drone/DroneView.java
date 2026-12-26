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

    enum Phase { OFF, PREPARING, ACTIVE, CLOSING }

    Phase phase();

    /** 当前实际到达的位置。未激活时为空，等待新区块期间保留上次有效位置。 */
    Optional<Vec3> position();
}
