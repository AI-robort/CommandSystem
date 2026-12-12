package org.blackhuhu.commandsystem.api.database.command_system;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackData;
import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.module.Module;

import java.util.concurrent.CompletionStage;

/**
 * 数据库下属的通用数据读取入口。原始文件按 {@link CommandSystemFileReader} 读取，
 * 业务快照按 {@link #read(DataObject, DirtyMarkTransfer)} 读取。两者共用本端的文件读取设施。
 * 客户端和服务端分别在本端登记快照读取方法。
 * 宿主在装配本端文件网、缓存和控制包之前确保游戏配置目录下的 command_system/ 存在。
 * 即使没有账号、没有选包或没有待烘焙文件也会创建目录。已有内容原样保留，创建失败时
 * 报告实际路径和原因，禁止改用工作目录。内置服务端与客户端可以共用目录，各自管理运行状态。
 *
 * <p>使用 {@code database.read(CommandSystemData.READ, args, dirty)} 或通过
 * {@code database.get(CommandSystemData.KEY, CommandSystemData.class)} 取得相同授权范围的入口。
 * Lua 和 HTML 中的 Lua 事件可通过 {@code command.read("manifest")} 请求同一快照。
 * 脚本、页面、样式及其 import 继续使用 {@link FileWeb} 的通用文件入口和依赖图，
 * 文件网的实际文件读取也经过本方法。脚本只能请求业务快照，不能指定物理路径。
 */
public interface CommandSystemData extends Module, CommandSystemFileReader {
    /** 本端数据库方法键。 */
    String KEY = "command_system";

    /** 由 {@link DatabaseRegistry#read(String, DataObject, DirtyMarkTransfer)} 在当前端执行。 */
    String READ = "command_system.read";

    /**
     * 客户端本地的文件网准备请求。调用 {@code database.read(PREPARE, args)}，
     * 参数仅含逻辑键，例如 {@code {"key":"pack://ui/build.html"}}。由当前账号的选包
     * 确定真实来源。文件网成功构建入口与全部依赖后才返回 {@code {"success":true}}。
     * 未选包、准备期间切包、缺文件或解析失败返回 false，非法参数异常完成。
     * 回执不携带节点、正文、物理路径或授权，不建立跨端订阅。
     *
     * <p>使用同一逻辑键调用 {@link FileWeb#retainRoot(String, Class)} 或作为 html.path
     * 打开页面即可接管。首个使用者接管临时持有，其他使用者各持有一次，分别按原规则归还。
     * 无人接管的入口在 200 个客户端 tick 后释放。换包、切号和断开连接使旧准备结果失效。
     */
    String PREPARE = "command_system.prepare";

    /**
     * 按业务键读取。普通请求只含非空字符串 key，例如 {@code {"key":"manifest"}}。
     * 仅按类型登记的多实例缓存另需非空字符串 id，例如 {@code {"key":"icons","id":"tower"}}，
     * 对应脚本调用 {@code command.read("icons", "tower")}。拒绝未知字段、未知键、缺失或多余的 id。
     * 请求不能指定来源、路径、账号、控制包、实现类或磁盘摘要。
     *
     * <ul>
     *     <li>本端已登记的控制包内容自动委托给当前绑定的 {@link ControlPackData#READ}，
     *     传入原内容键并沿用其私有缓存、权限、选包版本和通知。未选包、缺包或请求过期时
     *     直接失败，不尝试同名公共缓存或文件。</li>
     *     <li>其他键按 {@link CommandSystemDataRegistry} 的声明查询。优先交付当前有权访问的
     *     {@link ResourceCache.Published#fields()}，空快照也是命中。只交付字段，不交付 Java 实例。
     *     文件独立登记或同源本地缓存尚无发布时，才从文件网取得快照。交付文件前复核缓存，
     *     期间已有新发布时使用缓存。无权访问时禁止回退。</li>
     * </ul>
     *
     * <p>业务请求触发的磁盘访问与解析在后台进行。不得阻塞游戏、渲染或 Lua 执行线程等待结果。
     * 交付前复核调用范围。成功读取和弱监听覆盖同一版本，来源切换、有效数据变化或撤回时
     * 通知当前订阅者。读文件期间也要监听对应缓存的首次发布。缓存生效后，被遮蔽文件的
     * 变化不触发通知。失败不新增监听，不取消已有监听。关闭或失效的入口不能跟随账号重绑。
     *
     * @param args 不可变请求快照
     * @param dirty 可空的持续监听标记，由调用方持有并置净
     * @return 当前可读的完整业务快照。参数错误、绑定失效、未获授权、无可用成品或读取失败时异常完成
     */
    CompletionStage<DataObject> read(DataObject args, DirtyMarkTransfer dirty);
}
