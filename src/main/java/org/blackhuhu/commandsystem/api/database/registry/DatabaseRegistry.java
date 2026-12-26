package org.blackhuhu.commandsystem.api.database.registry;

import org.blackhuhu.commandsystem.api.database.cache.BakeFunction;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataHandle.Caller;
import org.blackhuhu.commandsystem.api.database.handle.CrossSideHandle;
import org.blackhuhu.commandsystem.api.database.handle.DataHandleProvider;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.storage.ModuleChildren;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.subsystem.file_save.Config;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileRegistry;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/**
 * 本逻辑端的数据库注册表。工厂键和句柄键分别登记，查询声明不构造业务实例。
 * 下属入口供本地管理代码及权限包装使用，不能直接交给网络调用方。
 */
public interface DatabaseRegistry extends ModuleChildren {
    /** 顶层路径只有一段，文件模块为 root_file 和模块键两段。 */
    Map<List<String>, Storage> storages();

    /** 句柄键与存储键独立选版。 */
    Map<String, Handle> handles();

    /** 手动登记本端存储类及其直接声明的下属方法，不替换已有声明。 */
    void registerStorage(String key, Class<? extends DataStorage> type);

    /** 文件模块的手动登记也使用同一套方法扫描和懒加载规则。 */
    FileRegistry fileRegistry();

    /** 手动登记仅供 get 查询的工厂，允许替换未使用的声明。需要登记下属方法时使用 registerStorage。 */
    void registerFactory(String key, Supplier<? extends DataStorage> factory);

    /** 手动登记句柄签发方法，直接替换本端同键句柄。自动注册由句柄类独立选版。 */
    void registerHandle(String key, DataHandleProvider provider);

    /** 手动登记调用方限制，与注解注册使用同一签发检查。 */
    void registerHandle(String key, Caller caller, DataHandleProvider provider);

    /**
     * 按键查找签发方法，传入本次申请已选定的数据表、原键和申请参数，同步返回句柄。
     *
     * @param key 句柄注册键
     * @param data 申请参数，无参时传 {@code null}
     * @return 本次签发的句柄。键未注册或申请被拒绝时，返回带错误码且不含桥的句柄
     */
    DataHandle call(String key, DataObject data);

    /**
     * 按注册键取得本端已经初始化的共享实例。同键的并发请求合并，不绑定任何账号。
     *
     * @param key 工厂注册键
     * @return 共享实例的异步结果，工厂未注册或创建失败时异常完成
     */
    CompletionStage<DataStorage> get(String key);

    /** 客户端取得玩家跨端入口。服务端无此入口。 */
    CrossSideHandle remote();

    record Handle(DataHandleProvider provider, boolean localOnly, Caller caller) {
        public Handle(DataHandleProvider provider, boolean localOnly) { this(provider, localOnly, Caller.BOTH); }
    }

    /** 单条存储声明。children 只查询该路径下一层，不创建当前存储。 */
    interface Storage extends ModuleChildren {
        Class<? extends DataStorage> type();

        /** 按本存储的烘焙键查询。注解方法优先用 Bake.value，未指定时用方法名。底层 BakeFunction 的键为 bake。 */
        Map<String, BakeFunction> bakes();

        Map<String, Config> defaultFiles();

        Map<String, Bridge> bridges();

        /** 仅显式预加载或调用下属方法时才初始化。 */
        DataStorage get();
    }

    interface Bridge {
        boolean needsDirtyMark();

        /** 权限包装传入本次授权的表、业务参数和本次签发的标记。普通桥忽略标记。 */
        CompletionStage<DataObject> call(DataTable table, DataObject data, DirtyMarkTransfer dirty);
    }
}
