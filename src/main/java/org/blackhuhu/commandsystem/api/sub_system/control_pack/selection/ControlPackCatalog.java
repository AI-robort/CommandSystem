package org.blackhuhu.commandsystem.api.sub_system.control_pack.selection;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.preview.ControlPackPreview;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletionStage;

/**
 * 服务端按当前玩家权限发布的只读目录。客户端后端通过
 * {@code database.get(ControlPackCatalog.KEY, ControlPackCatalog.class)} 取得本地快照视图。
 * 连接已验证但尚未建号或选包时也能查看获准的条目。读取目录不加载包内模块或脚本，不改变选包。
 *
 * <p>只有逻辑服务端生成可选包清单，包括单机的集成服务端。启动及数据包重载时，只识别
 * {@code data/<命名空间>/control_pack/packs/<包名>/build.json} 和
 * {@code config/command_system/custom/} 下的直属目录包与 ZIP 包。每个包根仅认自己的清单，
 * 不递归发现子包。共享目录、展示副本、旧目录和客户端 assets 均不参与扫描。
 * 客户端无需安装控制包，不上传本地清单，不能用本地文件覆盖服务端的目录或选择。
 *
 * <p>服务端建索引时按 {@link ServerControlPackCatalog} 检查两端注册入口，只解析包根
 * {@link Build#FILE_NAME}。列表只公开其中的 manifest 对象。{@code control_pack list}、列表同步和滚动只读取已发布的目录快照，
 * 不再探测、枚举或预热预览及各分区的业务文件。仅服务端有数据的包默认不进入玩家目录。
 * 可见但不完整的包可以展示清单，{@link Entry#selectable()} 为 false。
 * 清单中的字符串不会触发文件读取或脚本执行。只有 HTML 页面显式发起
 * {@code control_pack detail <pack:string>} 时后端才打开对应预览。正式选择单独使用
 * {@code control_pack select <pack:string>}。三者均由后端注册，页面决定何时调用。
 *
 * <p>客户端每次启动时，从本机模组的默认数据包导出公开文件，在标题页出现前完成。
 * 此步骤不扫描 custom、不发布选包清单。服务端启动及数据包重载成功时，按当前世界生效的
 * 资源再次刷新 {@code config/command_system/builtin/<命名空间>/<包名>/}。
 * 展示副本只包含重新生成的 build.json（manifest、common_build、client_build）
 * 及经同一分发规则批准的包内文件。保留包根相对路径，不预读预览，不公开私有配置。
 * 不得通过显示副本的旧版本继续公开已撤销的受管文件。
 * 副本生成失败不影响选包。资源包的清单、正文和枚举始终取自服务端生效的资源，
 * 原件缺失时读取失败，不会查找磁盘副本。
 * 副本仅供玩家查看，正式包的文件、import 和烘焙均不使用副本。
 * 文件网的 {@code builtin:} 前缀指向模组原件。
 */
public interface ControlPackCatalog extends Module {
    /** 客户端本地数据库键。目录的生命周期独立于当前包的文件根。 */
    String KEY = "controlPackCatalog";

    /** 相对于每个服务端 data 命名空间的唯一资源扫包根。 */
    String RESOURCE_ROOT = "control_pack/packs";

    /** 相对于服务端配置根 config/command_system/ 的自定义包目录。 */
    String CUSTOM_ROOT = "custom";

    /** 相对于本机配置根的可再生展示副本目录。 */
    String BUILTIN_ROOT = "builtin";

    /** @deprecated 仅供尚未迁移的扫描器使用。接入后只识别 {@link Build#FILE_NAME}，不回退或合并。 */
    @Deprecated
    String MANIFEST = "pack.json";

    /** 同一包名在不同来源或命名空间下各有独立的包键。 */
    enum Source {
        /** 服务端当前生效的 {@code data/<命名空间>/control_pack/packs/<包名>/}。 */
        RESOURCE,
        /** 服务端 {@code config/command_system/custom/} 下的目录包或 ZIP 包。 */
        CUSTOM
    }

    /**
     * 服务端从实际包根确定键和来源，从权限确定可选状态。清单独立保存在
     * {@link #manifest()} 中，任何同名字段都不能覆盖这些服务端属性。
     *
     * <p>清单为普通 JSON 对象，允许空对象。解析保留原始字段名、嵌套结构、列表顺序、
     * 值类型和显式空值，不筛选业务字段、补默认值或解释路径。非法、重复键或超限的清单
     * 整份拒绝。调用方用 {@link DataObject#get(String)} 等方法按需读取并自行处理缺失或类型不符。
     *
     * @param key 选包时原样传回的完整键，形如 {@code resource:example:demo} 或 {@code custom:demo}
     * @param source 真实读取来源
     * @param selectable 服务端按 {@link ServerControlPackCatalog#canSelectForPlayer} 给出的玩家可选状态。
     *                   提交时仍须复核。此值不表示 AI 使用权限
     * @param manifest 当前版本 build.json 中 manifest 对象的完整不可变快照，所有字段对获准查看本条目的玩家可见
     */
    record Entry(String key, Source source, boolean selectable, DataObject manifest) {}

    /**
     * @param ready 已收到当前连接及绑定的服务端清单，空清单也可以就绪
     * @param entries 服务端允许查看的条目，按完整包键排序且不重复。未就绪或已断连时为空
     * @param currentKey 服务端已确认的 {@link ControlPack#currentKey()}。未选择、断连、包缺失或
     *                   资格失效时为空。历史选择由服务端保留，不自动切换到其他包
     */
    record Snapshot(boolean ready, List<Entry> entries, Optional<String> currentKey) {}

    /**
     * 读取最近发布的不可变快照，不等待扫描、网络或副本写入。可从渲染线程或后端工作线程调用。
     * 登记监听和取快照在同一版本完成。清单、可用性、当前选择或连接绑定变化后置脏。
     * 仅打开、关闭或刷新预览内容不置脏清单，预览依赖的变更只通知对应的文件网订阅。
     * 切号或断连清空旧目录，旧连接、旧绑定或较早版本的回执不得覆盖当前状态。
     *
     * @param dirty 调用方持有并负责置净的弱监听标记，传 null 只读一次
     * @return 同一时刻的目录和确认状态，列表只读
     */
    Snapshot snapshot(DirtyMarkTransfer dirty);

    /**
     * 仅响应显式详情请求。服务端按真实连接复核目标包的可见性和预览权限，
     * 无需先建号、选包或切换当前包。可预览和可选择分别校验，任何一步都不写账号。
     * 猜中未公开的 AI 专用包键也不能取得其详情。
     * 取得该包的清单快照和 preview/ 访问范围，无需清单声明任何特定字段或入口。
     * 缺少预览目录时仍可读取清单。预览文件及依赖在页面指定后按需获取。
     * 未授权、目标包已下架或请求过期时异常完成，不影响当前选包、目录快照或其他预览。
     *
     * @param key 目标完整包键，例如 {@code custom:demo}，不能指定目录、文件或账号
     * @return 本次独立的异步预览，成功后由调用方负责关闭
     */
    CompletionStage<ControlPackPreview> openPreview(String key);
}
