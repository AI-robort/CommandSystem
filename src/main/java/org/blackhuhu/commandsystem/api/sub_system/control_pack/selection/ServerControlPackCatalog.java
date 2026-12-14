package org.blackhuhu.commandsystem.api.sub_system.control_pack.selection;

import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.RegisterFileMethod;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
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
 * <p>注册桥按逻辑端收集 {@link ControlPack#KEY} 下全部层级的胜出声明。
 * 独立服也保留 CLIENT 声明的键、目录和文件模板，仅用于检查包结构。
 * 不加载客户端业务类，不向服务端运行表装配客户端方法，不采信客户端上报的注册项。
 * 单机的集成服务端遵守同一规则。
 *
 * <p>服务端建索引时，只有包根清单读取正文。按各端文件名和注册模板检查结构，
 * 不读取业务文件正文，不打开预览，不实例化下属模块。目录包、ZIP 和资源包采用相同规则。
 * 一轮扫描完整成功后原子发布，查询只读已发布结果。资格变化须更新目录版本和相关授权。
 * 开始实际使用前，由宿主复核当前版本、目标包和调用者权限，拒绝过期请求。
 */
public interface ServerControlPackCatalog {
    /**
     * 单个胜出注册项在一个逻辑端的文件声明。仅包含本项直接声明的文件处理方法。
     *
     * @param key 根内的 {@link RegisterFileMethod#key()}，按端和键区分注册项
     * @param side 由 {@link RegisterFileMethod#side()} 展开后的 CLIENT 或 SERVER。
     *             COMMON 在各自胜出端分别产生声明
     * @param required 该胜出项的 {@link RegisterFileMethod#required()}
     * @param templates 已含继承目录的非空只读模板列表，遵守 {@link DataGetter#key()}，
     *                  不含来源前缀、包键或 client/、server/ 段
     */
    record Registration(String key, Side side, boolean required, List<String> templates) {}

    /**
     * 同一包、同一轮扫描的结构检查结果。只在服务端使用。缺项按注册键报告，
     * 不把内部文件名、模板或缺项清单放入玩家目录或指令回执。
     *
     * <p>一端完整要求该端至少有一个实际文件命中注册项，并满足该端所有必需项。
     * 即使没有必需项，空目录也不会获得资格。资格只说明文件结构满足要求，
     * 不保证文件内容能解析，也不能代替针对具体玩家或 AI 的授权。
     *
     * @param hasClient 至少一个 client/ 文件命中客户端注册项
     * @param hasServer 至少一个 server/ 文件命中服务端注册项
     * @param missingClient 客户端未满足的必需注册键，只读集合
     * @param missingServer 服务端未满足的必需注册键，只读集合
     * @param playerSelectable 客户端和服务端均完整
     * @param aiSelectable 服务端完整，允许继续检查具体 AI 的权限
     */
    record Eligibility(boolean hasClient, boolean hasServer, Set<String> missingClient,
                       Set<String> missingServer, boolean playerSelectable, boolean aiSelectable) {}

    /** 两端的只读注册声明，不含落选版本。无文件处理方法的可选项不参与检查。 */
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
