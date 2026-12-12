package org.blackhuhu.commandsystem.api.database.control_pack;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.module.Module;

import java.util.concurrent.CompletionStage;

/**
 * 当前账号所选控制包的只读数据。账号管理负责选包和同步，读取方只指定
 * {@link RegisterControlPackMethod} 登记的内容键。
 * 服务端按本次授权的账号解析，客户端按服务端确认的当前选包在本机解析。
 * 不同账号有各自的模块入口，同一逻辑端、同一包版本的不可变烘焙结果可以共享。
 * 客户端和内置服务端分别建立索引、烘焙和释放，不共用运行时缓存。
 *
 * <p>存储类以 COMMON 登记，读取键分别在 CLIENT 和 SERVER 登记为本地方法。
 * 客户端读取本地内容不授予服务端权限，服务端规则以服务端自己的结果为准。
 * 账号信息、文件路径、流、脚本实例和 GUI 状态均不进入烘焙快照。
 *
 * <p>跨端分发的外观另由
 * {@link org.blackhuhu.commandsystem.api.database.control_pack.render.RegisterControlPackRender}
 * 登记。收到其他控制包的外观不改变账号选择，也不授予对该包业务数据的读取权限。
 */
public interface ControlPackData extends Module {
    /** 本端存储键。 */
    String KEY = "control_pack";

    /** 交给 {@link DatabaseRegistry#read(String, DataObject, DirtyMarkTransfer)} 的读取键。 */
    String READ = "control_pack.read";

    /**
     * 参数仅接受非空白字符串字段 {@code key}。例如在登记了相应方法的端上，
     * {@code {"key":"tech_tree"}} 读取科技树，{@code {"key":"buildings"}} 读取建筑定义。
     * 所有内容都经 {@link ControlPackRegistry#registerMethod} 登记，按键精确匹配。
     * 未登记的键在访问文件前拒绝，禁止把键拼成文件名或用参数覆盖选包。
     *
     * <p>读取开始时固定账号、选包及数据版本。同一内容键和输入的并发首次请求共用一次烘焙，
     * 单个请求取消不影响其他请求。交付前复核绑定、选包和来源版本，即使切回同名包，
     * 也不能把旧请求交给新选择。某个账号换包不能清掉其他账号仍在用的共享成果。
     *
     * <p>成功读取和弱监听登记覆盖同一版本。对应数据成功替换、移除或当前选择失效时
     * 置脏，调用方自行置净并重新读取。未改变的条目不广播。重烘焙失败保留同一包、
     * 同一来源上次成功的结果，首次失败不发布半成品，也不借用其他包的数据。
     *
     * @param args 不含路径、包键或账号标识的业务参数
     * @param dirty 持续监听标记，null 表示只读一次
     * @return 不可变业务快照。无有效绑定、未选包、本端缺包、参数非法、未知键、
     *         首次烘焙失败或交付前选择已失效时异常完成，不自动选用默认包
     */
    CompletionStage<DataObject> read(DataObject args, DirtyMarkTransfer dirty);
}
