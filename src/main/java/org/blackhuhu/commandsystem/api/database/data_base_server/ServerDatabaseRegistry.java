package org.blackhuhu.commandsystem.api.database.data_base_server;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;

import java.util.Optional;
import java.util.UUID;

/**
 * 每个服务端维护两份 {@code Map<UUID, DataObject>} 索引。账号索引以 {@code accountId} 为键，
 * 玩家索引以 {@code playerId} 为键，指向该玩家当前账号在账号索引中的同一个不可变快照。
 * 一个玩家同一时刻只选中一个账号。切号后，原账号仍可按账号 UUID 查询。
 * 账号 UUID 由服务端分配，玩家 UUID 取自已验证的会话，两者均不使用 {@link DataObject#revision()}。
 *
 * <p>服务端主表按存储键保存注册类型，按读取键保存所属存储键和未绑定的读取方法。
 * 建立索引和切换绑定不复制主表。两条查询路径都按快照中的账号 UUID 定位存储。
 * 第一次获准通过 get 或 read 命中本地存储键时才为该账号
 * 建立一份 {@link DatabaseRegistry}，其中只为本次命中的存储键创建 {@link ModuleHandle}。
 * 后续命中已有句柄直接复用，缺少的键按需从主表取得类型并创建独立句柄。
 * 不同账号或服务器不共用句柄和实例。更新账号快照不替换已创建的存储。
 *
 * <p>宿主按已验证的调用来源绑定本次访问的账号。{@link Module#get}、{@link #read(String, DataObject)}
 * 和 {@link Module#release} 都限定在该账号内。同一账号、同一存储键的并发首次访问共享一个句柄。
 * 客户端发起的读取和监听只允许命中 COMMON 入口，交付结果前按账号过滤字段。
 * 服务端网络接收方作为本地调用者，在订阅有效期间持有该订阅的本地脏标记。发送变更信号前复核
 * 账号绑定和权限，取消订阅、绑定失效或断连时停止转发并释放该标记。
 * 账号解析、鉴权和存储实例选择均由服务端注册表完成。读取函数只在选定的实例上执行，
 * 接收原始业务参数和可选脏标记。注册表不向读取函数注入账号，也不向业务参数写入账号资料。
 * 业务参数不能选择账号。无有效绑定时拒绝访问，不回退到其他账号或全局实例。
 * 跨线程调用保留原绑定，交付结果和提交写入时复核其有效性。不得跨绑定缓存取得的实例。
 *
 * <p>显式指定 UUID 的方法仅供获准的服务端管理逻辑使用，不注册为读取入口或客户端请求桩。
 * 查询不改变调用方的绑定。存储查询返回本次授权范围内的访问入口，不能借此更改主表注册。
 * 取得入口不会创建账号存储或加载模块。绑定失效后，旧入口不能继续访问或跟随玩家切换账号。
 */
public interface ServerDatabaseRegistry extends DatabaseRegistry {
    /** 账号快照中存放账号 UUID 的字段名。 */
    String ACCOUNT_ID = "accountId";

    /** 账号快照中存放所属玩家 UUID 的字段名。 */
    String PLAYER_ID = "playerId";

    /**
     * 账号快照中选定的控制包键，例如 {@code custom.demo}。缺少字段表示尚未选择，
     * 包括未记录选包的旧存档。仅保存稳定键，不保存路径、文件内容或烘焙缓存。
     */
    String CONTROL_PACK_KEY = "controlPackKey";

    /**
     * 按本次调用已验证的账号绑定从账号索引读取快照，与 get 和 read 使用同一账号。
     * @throws SecurityException 没有有效账号绑定或无权读取
     */
    DataObject account();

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
     * 失败时两条索引均保持原状。更新资料不改变绑定版本，也不替换账号存储。
     *
     * <p>选包由服务端管理逻辑校验后写入 {@link #CONTROL_PACK_KEY}。提供该字段时必须是
     * 非空白字符串。恢复存档时保留暂时不可用的键，不隐式改选。当前账号选包发生变化时，
     * 在原绑定内更新选包版本、使旧包读取失效并通知该玩家。相同键重复写入、其他资料更新
     * 或非当前账号的选包变化都不触发当前玩家换包。切号时随新绑定交付目标账号的选择。
     *
     * @param accountId 服务端确认的目标账号 UUID
     * @param account 包含 {@link #ACCOUNT_ID} 和 {@link #PLAYER_ID} 的完整账号快照
     * @throws IllegalArgumentException 标识缺失、类型错误、账号与键不一致、试图更改所属玩家或选包键非法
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
