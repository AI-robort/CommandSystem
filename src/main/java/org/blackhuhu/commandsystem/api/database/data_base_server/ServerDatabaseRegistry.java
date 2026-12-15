package org.blackhuhu.commandsystem.api.database.data_base_server;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ServerControlPackCatalog;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.transfer.ControlPackTransfer;

import java.util.Optional;
import java.util.UUID;

/**
 * 每个服务端维护两份 {@code Map<UUID, DataObject>} 索引。账号索引以 {@code accountId} 为键，
 * 玩家索引以 {@code playerId} 为键，指向该玩家当前账号在账号索引中的同一个不可变快照。
 * 一个玩家同一时刻只选中一个账号。切号后，原账号仍可按账号 UUID 查询。
 * 账号 UUID 由服务端分配，玩家 UUID 取自已验证的会话，两者均不使用 {@link DataObject#revision()}。
 * 接收账号资料时隔离输入，查询返回的字段和嵌套内容只读。通过字段提交或原地修改输入
 * 都不能改变已发布的账号、绑定和选包。账号更新只经下述授权写入入口。
 *
 * <p>服务端主表按注册键保存存储类型的延迟解析入口及 {@link Bake} 方法声明，
 * 按完整读取键保存未绑定的数据获取方法。主表初始化不创建账号库或执行账号烘焙。
 * 建立索引和切换绑定不复制主表。两条查询路径都按快照中的账号 UUID 定位存储。
 * 首次获准访问缓存或通过 get、业务读取、文件读取或烘焙命中本地存储时，
 * 为该账号建立一份带独立缓存的 {@link DatabaseRegistry}。账号库初始化不触发烘焙。
 * 业务存储按需创建 {@link ModuleHandle}，新实例首次初始化成功后只触发该实例的烘焙方法。
 * 不同账号或服务器不共用句柄、实例或缓存。更新账号快照不替换已创建的存储。
 *
 * <p>宿主按已验证的调用来源绑定本次访问的账号。模块访问、{@link #cache()}、文件和业务读取
 * 都限定在该账号内。同一账号、同一存储键的并发首次访问共享一个句柄。
 * 客户端发起的业务读取和监听只允许命中 COMMON 入口，交付结果前按账号过滤字段。
 * 控制包请求仅通过 {@link ControlPackTransfer} 读取该次授权的子树。正式读取限于已选包的
 * client/，详情读取限于获准预览的包的 preview/。不得向本地 {@code readFile} 透传客户端完整键。
 * 服务端网络接收方作为本地调用者，在订阅有效期间持有该订阅的本地脏标记。发送变更信号前复核
 * 账号绑定和权限，取消订阅、绑定失效或断连时停止转发并释放该标记。
 * 账号解析、鉴权和存储实例选择均由服务端注册表完成。读取函数只在选定的实例上执行，
 * 接收原始业务参数和可选脏标记。注册表不向读取函数注入账号，也不向业务参数写入账号资料。
 * 业务参数不能选择账号。无有效绑定时拒绝账号存储访问，不回退到其他账号或全局实例。
 * 宿主可按已验证的玩家连接发布清单。查看清单不授予文件权限。显式详情请求另行复核
 * 目标包的可见性与预览权限，允许在建号前查看。两者均不访问账号存储或改变当前选择。
 * 跨线程调用保留原绑定，交付结果和提交写入时复核其有效性。不得跨绑定缓存取得的实例。
 *
 * <p>显式指定 UUID 的方法仅供获准的服务端管理逻辑使用，不注册为读取入口或客户端请求桩。
 * 查询不改变调用方的绑定。存储查询返回本次授权范围内的访问入口，不能借此更改主表注册。
 * 取得入口不会创建账号存储或加载模块。绑定失效后，旧入口不能继续访问或跟随玩家切换账号。
 */
public interface ServerDatabaseRegistry extends DatabaseRegistry {
    /** 仅服务端数据库宿主持有此入口。玩家绑定、账号存储视图和跨端查询均不授予目录管理权限。 */
    interface Host extends ServerDatabaseRegistry {
        /**
         * 返回本服务端的资格查询入口。可在玩家首次建号前使用，目录未就绪时拒绝选择。
         * @throws SecurityException 从玩家绑定或受限存储视图请求宿主入口
         */
        ServerControlPackCatalog controlPacks();
    }

    /** 账号快照中存放账号 UUID 的字段名。 */
    String ACCOUNT_ID = "accountId";

    /** 账号快照中存放所属玩家 UUID 的字段名。 */
    String PLAYER_ID = "playerId";

    /**
     * 按本次调用已验证的账号绑定从账号索引读取快照，与 get 和 read 使用同一账号。
     * @throws SecurityException 没有有效账号绑定或无权读取
     */
    DataObject account();

    /**
     * 服务端后端通过宿主注入的当前玩家绑定切换控制包，只更新本账号的
     * {@link ControlPack#ACCOUNT_FIELD}。
     * 保留其他账号字段，变更随账号存档，并通知客户端切换根。重复选择相同包不换代。
     * 只有服务端安装和发现包。玩家选包指令在建号前以及提交选择时，使用真实连接和当前目录
     * 按 {@link ServerControlPackCatalog#canSelectForPlayer} 复核资格，直接调用也遵守同一限制。
     * 不接受客户端传回的资格或 AI 身份。拒绝时不新建账号，不修改旧选择、文件根和订阅。
     * 切换后废弃旧的公开文件入口、在途请求和订阅，客户端无需预装文件。
     *
     * @param key 选包目录的 custom:包名 或 resource:命名空间:包名。旧单段磁盘包名和
     *            builtin:模组ID:包名仅供服务端兼容已有绑定。包名不能含目录，传 null 清除选择
     * @throws IllegalArgumentException 非法包键或路径
     * @throws SecurityException 当前绑定无效、未选账号、只有读取权限，或目标包不允许当前玩家选择
     */
    void selectControlPack(String key);

    /**
     * 供获准的服务端账号管理逻辑按 UUID 查找账号，不改变当前调用的绑定。
     *
     * @param accountId 服务端确认的账号 UUID
     * @return 对应账号快照，账号不存在时返回空
     * @throws SecurityException 无权查询目标账号
     */
    Optional<DataObject> account(UUID accountId);

    /**
     * 按玩家 UUID 取得当前账号，与按该账号 UUID 查询共享同一份快照。
     *
     * @param playerId 服务端确认的玩家 UUID
     * @return 当前账号快照，玩家尚未绑定账号时返回空
     * @throws SecurityException 无权查询目标玩家
     */
    Optional<DataObject> accountByPlayer(UUID playerId);

    /**
     * @param accountId 服务端确认的账号 UUID
     * @return 指定账号的独立存储入口，账号不存在时返回空
     * @throws SecurityException 无权访问目标账号
     */
    Optional<DatabaseRegistry> storageByAccount(UUID accountId);

    /**
     * 在同一次绑定校验中解析玩家的当前账号，与 {@link #storageByAccount(UUID)} 共用
     * 该账号的存储表和模块实例。玩家 UUID 只用于查询玩家索引。
     *
     * @param playerId 服务端确认的玩家 UUID
     * @return 当前账号的存储入口，玩家尚未绑定账号时返回空
     * @throws SecurityException 无权访问目标玩家的当前账号
     */
    Optional<DatabaseRegistry> storageByPlayer(UUID playerId);

    /**
     * 写入完整账号快照。两个标识都必须是 UUID，账号标识必须与映射键相同，
     * 玩家标识须经服务端核验，更新时不得变更账号归属。
     * 玩家首次建号时同时建立两条索引。已有当前账号时，新建其他账号只增加账号索引，
     * 由 Backend 通过 {@link #bindAccount(UUID, UUID)} 显式切换。
     * 更新当前账号时原子替换两个索引中的快照，更新非当前账号时只替换账号索引。
     * 新建或修改玩家选包字段须执行与 {@link #selectControlPack} 相同的资格检查。
     * 从存档恢复的历史包键只作记录，未经当前目录复核不得开通正式包访问。
     * 失败时两条索引均保持原状。更新资料不改变绑定版本，也不替换账号存储。
     *
     * @param accountId 服务端确认的目标账号 UUID
     * @param account 包含 {@link #ACCOUNT_ID} 和 {@link #PLAYER_ID} 的完整账号快照
     * @throws IllegalArgumentException 标识缺失、类型错误、账号与键不一致或试图更改所属玩家
     * @throws SecurityException 无写权限或目标绑定已失效
     */
    void putAccount(UUID accountId, DataObject account);

    /**
     * 将玩家索引指向该玩家名下已有账号的最新快照。切换时原子更新玩家索引和绑定版本
     * {@code epoch}，使旧绑定失效。重复选择当前账号不改变版本。失败时保留原绑定。
     * 切换不复制或销毁任一账号的存储。
     *
     * @param playerId 服务端确认的玩家 UUID
     * @param accountId 要切换到的账号 UUID
     * @throws IllegalArgumentException 账号不存在或不属于该玩家
     * @throws SecurityException 无切换权限或原绑定已失效
     */
    void bindAccount(UUID playerId, UUID accountId);
}
