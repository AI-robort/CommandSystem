package org.blackhuhu.commandsystem.api.dashboard.drone;

import net.minecraft.world.phys.Vec3;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.database.terrain.TerrainView;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;

import java.util.Optional;
import java.util.concurrent.CompletionStage;

/**
 * 客户端独立的无人机指挥视角。由 dashboard 管理，每个客户端至多一个会话。
 * 调用与状态交付均在客户端主线程。默认按 V 进入，再按 V 取消准备或退出。
 * 其他界面在前台时由该界面处理输入。
 *
 * <p>一次成功进入只创建一个透明、不暂停游戏的 Screen。Screen 使用自身的静态
 * 创建方法实例化 {@link GuiVM}，实例属于本次会话。打开背包等界面只暂停本屏输入，
 * 不释放相机、页面、脚本或地形观察。前台重新空闲时恢复原屏，重复初始化或调整
 * 窗口大小也不重新创建 GuiVM。仅本屏在前台时，Esc 表示退出无人机。
 */
public interface DroneView {
    /** 当前账号控制包内的页面，账号与包键由数据库解析。 */
    String PAGE = ControlPack.KEY + ":drone_selector/pages/main.html";

    /** COVERED 仍处于无人机视角，由其他 Screen 暂时占用前台。 */
    enum Phase { OFF, PREPARING, ACTIVE, COVERED }

    Phase phase();

    /**
     * 从玩家所在位置开始。准备页面，
     * 通过 {@link TerrainView} 取得地形。两者就绪且世界、玩家和选包仍有效时，
     * 才在前台空闲时接管相机并显示界面。等待期间不阻塞游戏，不强行关闭其他屏幕。
     * 准备中重复调用共用本次结果，已进入时直接成功，不重新打开被遮挡的界面。
     *
     * @return 成功接管后为 true。未选包、缺少页面、准备失败、超时或取消时为 false，
     *         释放本次资源并保持原视角。意外程序错误在清理后异常完成
     */
    CompletionStage<Boolean> enter();

    /** 当前相机的眼部位置与朝向。角度沿用 Minecraft 的度数，正俯角朝下。 */
    record Pose(Vec3 position, float yaw, float pitch) {}

    /** 只在 ACTIVE 或 COVERED 时有值，坐标属于独立相机，玩家本体不随相机移动。 */
    Optional<Pose> pose();

    /**
     * 仅在 ACTIVE 时尝试移动和旋转相机。地形未就绪、超出观察范围或当前不能操作时，
     * 返回 false 并保留原画面。相机位置与角度一起生效。
     *
     * @throws IllegalArgumentException 坐标或角度非有限值，或俯角不在 20 至 90 度之间
     */
    boolean tryPose(Pose pose);

    /**
     * 取消准备或结束会话。重复调用无副作用。切号、换包、死亡、换世界、断连或失去
     * 相机控制权时同样结束。先使旧回调及旧屏幕失效，再关闭本次 GuiVM 和地形观察。
     * 只还原仍由本会话接管的相机和屏幕，不关闭其他界面，不允许旧屏幕再次弹出。
     */
    void exit();
}
