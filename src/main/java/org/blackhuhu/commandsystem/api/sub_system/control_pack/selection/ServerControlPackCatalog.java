package org.blackhuhu.commandsystem.api.sub_system.control_pack.selection;

import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.RegisterBuild;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.util.Side;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 服务端宿主通过 {@link ServerDatabaseRegistry.Host#controlPacks()} 取得的只读控制包目录。
 * 每个逻辑服务端独立维护，不要求已创建玩家账号。资格查询不创建账号、切换包或授予文件读取权。
 * 客户端只接收 {@link ControlPackCatalog} 中面向该玩家的条目。
 *
 * <p>接入 Build 后按端收集 {@link RegisterBuild} 胜出声明。独立服从扫描元数据取得
 * 客户端必需键和后缀，不加载客户端类，不执行客户端解析或采信客户端上报的资格。
 * 建目录索引只解析包根 {@link Build#FILE_NAME}，按本端专属分区与公共分区的有效入口
 * 检查包根相对路径。不读取业务文件正文，不打开预览。正式授权前还须核验完整依赖图，
 * 拒绝非公共文件跨端引用，失败不能建号或替换当前选包。
 * 目录、ZIP 和资源包采用同一规则。集成服务端与独立服一致。
 *
 * <p>默认客户端必需 client_build.gui.drone，服务端必需 server_build.lua.main。
 * 只匹配指定键，不固定文件名。公共数据不能替代仅在指定端注册的模块。
 * 具体层、按键和脚本内容留给获准的一端校验。扫描完整后原子发布，变更更新目录和相关授权。
 * 真正选用前复核当前版本、包和调用者，拒绝过期请求。
 */
public interface ServerControlPackCatalog {
    /** 采用 Build 入口的目录。业务查询仍沿用本接口的资格和权限方法。 */
    interface WithBuild extends ServerControlPackCatalog {
        /** 本次检查实际使用的两端只读元数据，COMMON 已展开，不含落选版本或包内路径。 */
        List<Build.Registration> buildRegistrations();
    }

    /** @deprecated 仅供旧扫描器使用。Build 版本以 {@link Build.Registration} 为准。 */
    @Deprecated
    record Registration(String key, Side side, boolean required, List<String> templates) {}

    /**
     * 同一包、同一轮扫描的结构检查结果。只在服务端使用。缺项按注册键报告，
     * 不把内部文件名、模板或缺项清单放入玩家目录或指令回执。
     *
     * <p>一端完整要求至少有一个已登记入口指向本端合法文件，并满足该端全部必需入口。
     * 即使没有必需项，空目录也不会获得资格。资格只说明文件结构满足要求，
     * 不保证文件内容能解析，也不能代替针对具体玩家或 AI 的授权。
     *
     * @param hasClient 至少一个已登记的客户端或公共入口指向有效包内文件
     * @param hasServer 至少一个已登记的服务端或公共入口指向有效包内文件
     * @param missingClient 客户端缺失必需入口的模块键，只读集合
     * @param missingServer 服务端缺失必需入口的模块键，只读集合
     * @param playerSelectable 客户端和服务端均完整
     * @param aiSelectable 服务端完整，允许继续检查具体 AI 的权限
     */
    record Eligibility(boolean hasClient, boolean hasServer, Set<String> missingClient,
                       Set<String> missingServer, boolean playerSelectable, boolean aiSelectable) {}

    /** @deprecated 旧文件模板检查使用。接入后查询 {@link WithBuild#buildRegistrations()}。 */
    @Deprecated
    List<Registration> registrations();

    /**
     * @param packKey 完整选包键，例如 {@code custom:demo} 或 {@code resource:example:demo}
     * @return 包括不完整包及 AI 专用包的检查结果。未就绪、键无效、清单无效或包已下架时为空
     */
    Optional<Eligibility> eligibility(String packKey);

    /**
     * 供玩家清单和后端选包指令使用。检查双端完整性、当前玩家的可见性与选择权限。
     * 首次建号前也可检查。身份来自服务端已验证的连接，不能由指令参数指定。
     *
     * @param playerId 已验证的玩家 UUID
     * @param packKey 完整选包键
     * @return 当前玩家可选时为 true。未就绪、未知包或身份失效时为 false
     */
    boolean canSelectForPlayer(UUID playerId, String packKey);

    /**
     * 仅供服务端 AI 宿主使用。纯服务端包和双端包均须满足服务端必需项，
     * 并由宿主明确允许指定 AI 使用该包。无授权规则、未知 AI 或未知包均拒绝。
     * 此查询不通过玩家选包指令，不借用玩家账号，不改变任何玩家的当前包。
     *
     * @param aiKey 宿主确认的 AI 标识，不能取自客户端请求或包清单中的自我声明
     * @param packKey 完整选包键
     * @return 结构合格且该 AI 已获授权时为 true
     */
    boolean canUseForAi(String aiKey, String packKey);
}
