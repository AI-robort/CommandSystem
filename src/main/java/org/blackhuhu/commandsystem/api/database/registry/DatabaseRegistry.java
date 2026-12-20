package org.blackhuhu.commandsystem.api.database.registry;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.database.handle.CrossSideHandle;
import org.blackhuhu.commandsystem.api.database.handle.DataHandleProvider;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;

import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/** 本逻辑端的数据库注册表。工厂键和句柄键分别登记，注册时不执行方法。 */
public interface DatabaseRegistry {
    /** 手动登记数据存储工厂，直接替换本端同键工厂。各数据表按需创建自己的实例。 */
    void registerFactory(String key, Supplier<? extends DataStorage> factory);

    /** 手动登记句柄签发方法，直接替换本端同键句柄。自动注册由句柄类独立选版。 */
    void registerHandle(String key, DataHandleProvider provider);

    /**
     * 按键查找签发方法，传入本次申请已选定的数据表、原键和申请参数，同步返回句柄。
     *
     * @param key 句柄注册键
     * @param data 申请参数，无参时传 {@code null}
     * @return 本次签发的句柄。键未注册或申请被拒绝时，返回带错误码且不含桥的句柄
     */
    DataHandle call(String key, DataObject data);

    /**
     * 按工厂键异步创建数据存储实例，立即返回。每次调用由对应工厂创建新实例，交由数据表初始化和复用。
     *
     * @param key 工厂注册键
     * @return 新实例的异步结果，工厂未注册或创建失败时异常完成
     */
    CompletionStage<DataStorage> get(String key);

    /** 客户端取得玩家跨端入口。服务端无此入口。 */
    CrossSideHandle remote();
}
