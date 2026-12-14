package org.blackhuhu.commandsystem.api.dashboard.drone;

import net.minecraft.world.phys.Vec3;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.drone.DroneState;
import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.html.HtmlPage;
import org.blackhuhu.commandsystem.api.sub_system.html.file.ScreenPageSource;

import java.util.Optional;
import java.util.concurrent.CompletionStage;

/**
 * 以 {@link #KEY} 注册的客户端后端模块，每个逻辑客户端至多一架无人机。
 * 调用和相机切换在客户端主线程进行。V 键只提交 {@link #TOGGLE} 指令。
 * {@code dashboard.drone} 负责按键和屏幕，后端协调观察与移动，{@link DroneState} 保存视角数据。
 * 其他界面在前台时由该界面处理输入。
 *
 * <p>画面就绪以当前客户端世界实际收到的区块为准，占位空区块不算就绪。
 * 地形数据库仅由逻辑服务端持有。单人游戏也不从客户端直接访问集成服务端的存储。
 * 服务端按真实连接和已选包验证观察请求，围绕无人机加载并同步当前维度的区块和实体。
 * 范围受玩家视距、服务端限制和世界边界约束。退出时撤销无人机的临时加载并恢复玩家跟踪。
 *
 * <p>进入视角时自动打开一个透明、不暂停游戏的 Screen。Screen 的静态创建方法为本次
 * 会话创建一个 {@link GuiVM}，将 {@link #PAGE} 作为 {@code html.path} 传入。
 * Screen 在整个会话中持有同一个 {@link MainPage} 引用和 GuiVM。由其中的 {@link HtmlPage}
 * 持有文件网根节点并监听依赖，Screen 不再另行读取或订阅主文件。
 *
 * <p>打开背包等界面时只暂停本屏输入。临时离开前台触发的 {@code Screen.removed()}
 * 不结束会话。前台重新空闲时恢复原屏，保留相机、主页面和脚本。仅本屏在前台时，
 * Esc 表示退出无人机。
 */
public interface DroneView extends Module {
    /** 客户端后端注册键。 */
    String KEY = "drone";

    /** 由 V 键发出的本地后端指令。准备中重复按键会取消本次请求。 */
    String TOGGLE = "drone toggle";

    /**
     * 在客户端世界创建独立无人机实体，不加入世界实体列表，不切相机、不打开页面或申请区块。
     * 缺少世界时延迟到世界可用。相同世界内重复初始化保留已有实体和数据。
     * 只有显式进入指令才能接管相机。
     */
    @Override void init(DataObject data);

    /** 对应服务端已选包的 client/drone_selector/pages/main.html。文件键中不拼接包键。 */
    String PAGE = ControlPack.KEY + ":drone_selector/pages/main.html";

    /**
     * 当前控制包的可选按键表，对应包内 client/drone_selector/keybindings.json。
     * 创建 Screen 前与主页面使用同一份已验证的选包绑定。每次打开重新取表，恢复前台和
     * 窗口缩放复用原表。文件不存在时沿用默认输入，解析失败时放弃本次进入并报告出错位置。
     * V 的实际切换键和 Esc 由宿主优先处理，控制包不能覆盖退出操作。
     */
    String KEYBINDINGS = ControlPack.KEY + ":drone_selector/keybindings.json";

    /** STANDBY 时使用玩家视角并保留无人机。COVERED 时仍在无人机视角，由其他 Screen 占用前台。 */
    enum Phase { OFF, PREPARING, ACTIVE, COVERED, STANDBY }

    Phase phase();

    /** Screen 持有的主页面引用。调用方只能查看绑定，页面的创建和释放由无人机会话负责。 */
    interface MainPage {
        /** 进入视角时服务端确认的正式选包键，预览其他包不会改变此值。 */
        String packKey();

        /** 固定的主文件入口，{@link ScreenPageSource#entryPath()} 始终返回 {@link DroneView#PAGE}。 */
        ScreenPageSource source();

        /** 本屏持有的 {@link GuiVM#id()}，用于识别本次界面实例。 */
        int guiVmId();
    }

    /**
     * 仅在 ACTIVE 和 COVERED 时返回本屏持有的同一引用。重复进入、重排窗口、恢复前台、
     * 主文件及其 import 热更新均不更换引用。更新失败时继续显示上次成功发布的内容。
     * 退出后返回空，下一次进入即使选择同一个包也创建新引用。
     */
    Optional<MainPage> mainPage();

    /**
     * 首次进入从玩家所在位置开始。从 STANDBY 恢复时复用同一个实体，按保留的位置
     * 重新申请观察，不以玩家新位置覆盖旧姿态。确认账号、正式选包、主文件及目标区块就绪后，
     * 在前台空闲时接管相机并自动打开绑定该包主文件的 Screen。两者都成功才进入 ACTIVE。
     * 等待期间不阻塞游戏，不强行关闭其他屏幕，不从预览或本机展示副本取得主文件。
     * 准备中重复调用共用本次结果，已进入时直接成功，不重新打开被遮挡的界面。
     *
     * @return 成功接管后为 true。未选包、缺少页面、准备失败、超时或取消时为 false，
     *         释放本次资源并保持原视角。意外程序错误在清理后异常完成
     */
    CompletionStage<Boolean> enter();

    /** 当前相机的眼部位置与朝向。角度沿用 Minecraft 的度数，正俯角朝下。 */
    record Pose(Vec3 position, float yaw, float pitch) {}

    /**
     * 暂时返回玩家视角。停止未完成的移动，保留本帧位置、朝向、正交缩放和实体。
     * 释放远处区块及本次页面，恢复时重新打开该控制包的主文件。准备中取消恢复仍保留原视角数据。
     * 当前没有会话或已在待机时无副作用。
     */
    void standby();

    /** 已有视角数据时返回当前或待机姿态，玩家本体移动不改变它。 */
    Optional<Pose> pose();

    /**
     * 仅在 ACTIVE 时尝试移动和旋转相机。地形未就绪、超出观察范围或当前不能操作时，
     * 返回 false 并保留原画面。相机位置与角度一起生效。
     *
     * @throws IllegalArgumentException 坐标或角度非有限值，或俯角不在 20 至 90 度之间
     */
    boolean tryPose(Pose pose);

    /**
     * 平滑移动相对世界坐标增量。组件通过本屏上下文执行
     * {@code drone move <dx> <dy> <dz> <毫秒>}，不需要传入界面编号。
     * 连续输入以尚未到达的目标为基点累加，从当前画面平滑过渡到新目标。
     * 仅在 ACTIVE 时接受。所需区块未到达时暂停推进，退出时取消。
     *
     * @return 本次目标是否受理，不表示已经到达
     * @throws IllegalArgumentException 增量非有限值或时长不为正
     */
    boolean moveBy(Vec3 delta, long millis);

    /**
     * 对应 {@code drone teleport <x> <y> <z>}。使用当前维度的绝对眼部坐标，
     * 保留朝向，取消原平滑目标。目标区块就绪后一次切换，不经由中间坐标。
     * 只移动无人机，不传送玩家。
     *
     * @return ACTIVE 且目标在允许范围内时受理，否则保留原目标并返回 false
     * @throws IllegalArgumentException 坐标非有限值
     */
    boolean teleport(Vec3 position);

    /**
     * 对应 {@code drone zoom <档数>} 和未被组件消费的滚轮输入。正值拉近，负值拉远。
     * 正交投影直接改变可见范围，绘制与裁剪同步缩放。无人机画面不绘制云层。
     * 不修改玩家的视场角、云层或视距设置。
     *
     * @return ACTIVE 且缩放发生变化时为 true
     * @throws IllegalArgumentException 档数非有限值
     */
    boolean zoom(double steps);

    /**
     * 彻底结束会话并清空保存的视角。Esc 和模块释放使用此入口。重复调用无副作用。
     * 切号、换包、死亡、换世界、断连或失去
     * 相机控制权时同样结束。先撤下主页面引用并使旧回调及旧屏幕失效，再关闭本次 GuiVM，
     * 由 HTML 层归还文件网根节点并解除监听。旧引用不能跟随账号切换到另一控制包。
     * 只还原仍由本会话接管的相机和屏幕，不关闭其他界面，不允许旧屏幕再次弹出。
     */
    void exit();
}
