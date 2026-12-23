package org.blackhuhu.commandsystem.api.database.bridge;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;

import java.nio.file.Path;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/** 仅捕获未绑定的方法、目标和权限。签发、选择子项和关联文件都不会调用存储工厂。 */
public interface BridgeFactory<T extends DataStorage> {
    /** 未绑定的实例方法引用。账号表在调用时传入。 */
    @FunctionalInterface
    interface Read<T, I> {
        CompletionStage<DataObject> apply(T storage, DataTable table, I input);
    }

    /** 与普通桥接收相同的业务参数，最后再传入本次签发的脏标记。 */
    @FunctionalInterface
    interface MarkedRead<T> {
        CompletionStage<DataObject> apply(T storage, DataTable table, DataObject input, DirtyMarkTransfer dirty);
    }

    /** 准备阶段可异步读取。提交动作在授权复核后同步取得可写节点，两种入口均不可留到下次调用。 */
    @FunctionalInterface
    interface Write<T> {
        CompletionStage<Function<DataNode, DataObject>> prepare(T storage, DataNode node, DataObject input);
    }

    /** 读取方法。签发时和每次调用前后均复核授权，调用参数另由请求检查方法核验。 */
    PermissionBridge wrap(Read<T, DataObject> read, BooleanSupplier allowed);

    PermissionBridge wrap(Read<T, DataObject> read, BooleanSupplier allowed,
                          Predicate<DataObject> accepts);

    PermissionBridge wrap(MarkedRead<T> read, BooleanSupplier allowed);

    PermissionBridge wrap(MarkedRead<T> read, BooleanSupplier allowed, Predicate<DataObject> accepts);

    /** 按 @RegisterDataBridge 的业务键绑定已选版方法，签发时不加载实例。 */
    PermissionBridge wrap(String bridgeKey, BooleanSupplier allowed);

    PermissionBridge wrap(String bridgeKey, BooleanSupplier allowed, Predicate<DataObject> accepts);

    /** 在目标实例就绪后才能确定文件路径时，借用本次签发的脏标记登记本端文件监听。 */
    PermissionBridge watch(Read<T, DirtyMarkTransfer> read, BooleanSupplier allowed);

    /** 由签发时确定的业务键区分动态文件快照。与 @Bake 配合，依赖变化后重新定位。 */
    PermissionBridge snapshot(String variant, Read<T, DirtyMarkTransfer> read,
                              BooleanSupplier allowed);

    /**
     * 写入可异步准备。返回的函数是实际提交动作，仅在再次检查本次授权和参数后执行。
     * 成功提交后通知同源的所有读取桥。写入不参与烘焙。
     */
    PermissionBridge write(Write<T> prepare,
                           BooleanSupplier allowed, Predicate<DataObject> accepts);

    /** 选择下级注册路径，实际使用时才取得该路径的本端共享实例。 */
    <C extends DataStorage> BridgeFactory<C> child(String key, Class<C> type);

    /** 为本次读取声明本地源文件，监听交给本端公共文件服务。 */
    BridgeFactory<T> source(Path file);
}
