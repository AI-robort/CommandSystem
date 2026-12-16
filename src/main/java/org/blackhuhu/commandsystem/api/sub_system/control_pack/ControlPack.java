package org.blackhuhu.commandsystem.api.sub_system.control_pack;

import org.blackhuhu.commandsystem.api.database.FileModule;
import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.database.command_system.FileRegistration;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.RegisterBuild;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.preview.ControlPackPreview;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ControlPackCatalog;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ServerControlPackCatalog;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.transfer.ControlPackTransfer;

import java.util.Optional;

/**
 * 通过 {@link RegisterFileMethod} 挂在 {@link CommandSystemFiles} 下的控制包来源。
 * 服务端从 {@link ServerDatabaseRegistry#account()} 取得选包，客户端只采用服务端确认的
 * 当前账号快照。模块保存该绑定的包键，账号快照更新时同步更新，切号或断连时清除旧绑定。
 * 后端通过 {@link ControlPackCatalog} 查询目录。HTML 页面自行决定何时调用后端注册的
 * {@code control_pack select <pack:string>} 指令。服务端校验通过后由后端使用绑定的
 * {@link ServerDatabaseRegistry#selectControlPack} 修改当前选择。
 *
 * <p>下属类使用 {@link RegisterFileMethod} 登记，直属项填 {@code parent = "controlPack"}。
 * 文件处理方法只负责读取。服务端按 {@link RegisterBuild} 的两端胜出声明核对
 * {@link Build#FILE_NAME} 中的逻辑入口和对应文件，实际位置由当前包决定。
 * 玩家使用需双端完整，指定 AI 仅需服务端完整且获得单独授权。
 * 检查入口见 {@link ServerControlPackCatalog}。失去玩家资格时停用已有的正式包访问。
 * 安装目录和展示副本由本根的 {@link FileRegistration} 声明，不参与包内文件匹配。
 * 查找子模块时只传子模块键，
 * 读取其数据时使用 {@code controlPack:} 加上方法声明的包内相对路径，路径中不含包键。
 *
 * <p>只有服务端持有真实包根。{@code custom:包名} 取自服务端
 * {@code config/command_system/custom/} 下选定的目录或 ZIP，{@code resource:命名空间:包名}
 * 取自服务端生效的 {@code data/<命名空间>/control_pack/packs/<包名>/}。每个选包只绑定一个根。
 * 旧键仅供服务端兼容读取，不能使旧包的私有文件自动公开或成为缺失文件的回退来源。
 *
 * <p>{@code database.readFile("controlPack:pages/main.html", dirty)} 只接收包内相对路径。
 * 同一包的客户端、服务端和公共入口均相对包根。客户端只通过 {@link ControlPackTransfer}
 * 取得 {@link Build#CLIENT_BUILD} 与 {@link Build#COMMON_BUILD} 的公开文件图。服务端业务只用
 * {@link Build#SERVER_BUILD} 和公共文件图。枚举、监听、import、直接读取和烘焙使用相同授权。
 * 禁止借包内路径取得总配置原件、预览、其他包、本机同名包或 builtin 展示副本。
 * 查看各包的清单应使用 {@link ControlPackCatalog}，无需选包或拼接磁盘路径。
 * 未绑定账号或未选包时读取和烘焙以 {@link IllegalStateException} 异常完成。
 *
 * <p>目录和 {@link ControlPackPreview} 独立于当前包。查看任意包的详情都不调用
 * {@link ServerDatabaseRegistry#selectControlPack}，不更改当前键、文件根版本、文件图、
 * 监听或子模块生命周期，也不重建当前 LuaRef 或打断无人机页面。
 *
 * <p>展示数据仅由客户端沿入口预热，或按 {@link Bake} 声明及实际请求在本地烘焙。服务端只提供授权文件的
 * 版本和按需请求的原文，服务端自己的业务烘焙不随展示请求执行。首次就绪时仅为当前包准备数据。
 * 尚未选包时，依赖选包的方法直接结束。控制包重资产使用 {@link Cache.PersistentSource}
 * 和 {@link Cache.PersistentBaker}，再次加载同一版本时优先复用本地成品。
 * 首次选包或换包时由后端模块自行读取获准的 Build 入口，并按需要加载或补烘。
 * 只有主动使用文件网的后端才展开 import，按需读取复用同版任务。
 *
 * <p>服务端监听实际文件和资源重载。文件修改、替换或删除时，经数据库订阅通知客户端，
 * 由客户端使对应版本失效并置脏原标记。下一次按原键读取时复核版本，命中有效缓存无需重传正文。
 * 换包时置脏受影响的标记并停止旧包监听，下一次成功读取在新包内登记监听。
 *
 * <p>换包即使没有切号，也要使旧请求失效。旧请求不得向新绑定交付结果或写入其缓存，
 * 先切走再切回同一个包也不能恢复旧请求。
 */
public interface ControlPack extends FileModule {
    /** 文件系统直属注册键，也是控制包文件读取键的前缀。 */
    String KEY = "controlPack";

    /** 账号快照中的非空白字符串字段。缺失表示尚未选择控制包。 */
    String ACCOUNT_FIELD = "controlPackKey";

    /** @deprecated 旧版加载器的目录名。分区协议使用 {@link Build#CLIENT_BUILD}，不拼接端目录。 */
    @Deprecated
    String CLIENT_ROOT = "client";

    /** @deprecated 旧版加载器的目录名。分区协议使用 {@link Build#SERVER_BUILD}，不拼接端目录。 */
    @Deprecated
    String SERVER_ROOT = "server";

    /** 当前获准使用的正式包键。无绑定、未选包或资格失效时为空。历史存档键不授予读取权限。 */
    Optional<String> currentKey();
}
