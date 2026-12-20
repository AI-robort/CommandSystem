package org.blackhuhu.commandsystem.api.database.data_base_server;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.SystemAccount;
import org.blackhuhu.commandsystem.api.database.handle.DataHandle;
import org.blackhuhu.commandsystem.api.database.identity.CallIdentity;
import org.blackhuhu.commandsystem.api.database.registry.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.table.DataTable;

import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * 服务端按账号 UUID 管理数据表。同一账号复用同一张表，不同账号各自独立。
 * 玩家切号或断线时保留原账号的数据表，账号销毁时释放对应的表。
 * 继承的注册、句柄调用和工厂查询均使用 {@link #getRegistry()} 返回的注册表。
 */
public interface ServerAccountManager extends SystemAccount, DatabaseRegistry {
    /** 返回本逻辑服务端持有的注册表。所有账号共用此表，与客户端独立。 */
    DatabaseRegistry getRegistry();

    /**
     * 按身份证选表，通过服务端注册表同步签发句柄。玩家使用当前绑定的账号表，
     * 本端系统调用使用 {@link #getSystemAccount()}。签发时不等待数据加载。
     *
     * @param identity 已核验的调用身份证，网络请求只接受由实际连接确定的玩家身份
     * @param HandleKey 句柄注册键
     * @param data 申请参数，无参时传 {@code null}
     * @return 本次签发的句柄。身份或绑定无效、键未注册或申请被拒绝时，返回带错误码且不含桥的句柄
     */
    DataHandle call(CallIdentity identity, String HandleKey, DataObject data);

    /**
     * 根据已核验的玩家 UUID 查询当前绑定的账号 UUID。
     *
     * @throws NoSuchElementException 玩家没有有效的账号绑定
     */
    UUID getAccountUuid(CallIdentity.PlayerIdentity playerUuid);

    /**
     * 根据账号 UUID 取得该账号的数据表。
     *
     * @throws NoSuchElementException 账号不存在或已销毁
     */
    DataTable getDataTable(UUID accountUuid);

    /**
     * 创建对应的账号
     * @param playerIdentity
     * @return
     */
    boolean createAccount(CallIdentity.PlayerIdentity playerIdentity);

    /**更改账号所属
     *
     * @param playerIdentity
     * @param accountUuid
     * @return
     */
    boolean setAccount(CallIdentity.PlayerIdentity playerIdentity,UUID accountUuid);

    /**保存,加载数据
     *
     */
    void Load();

    void save();

}
