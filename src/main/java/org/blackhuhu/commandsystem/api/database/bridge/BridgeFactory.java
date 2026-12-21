package org.blackhuhu.commandsystem.api.database.bridge;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;

import java.nio.file.Path;
import java.util.concurrent.CompletionStage;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** 仅捕获未绑定的方法、目标和权限。签发、选择子项和关联文件都不会调用存储工厂。 */
public interface BridgeFactory<T extends DataStorage> {
    /** 读取方法。签发时和每次调用前后均复核授权，调用参数另由请求检查方法核验。 */
    PermissionBridge wrap(BiFunction<T, DataObject, CompletionStage<DataObject>> read, BooleanSupplier allowed);

    PermissionBridge wrap(BiFunction<T, DataObject, CompletionStage<DataObject>> read, BooleanSupplier allowed,
                          Predicate<DataObject> accepts);

    /** 在目标实例就绪后才能确定文件路径时，借用本次签发的脏标记登记本端文件监听。 */
    PermissionBridge watch(BiFunction<T, DirtyMarkTransfer, CompletionStage<DataObject>> read, BooleanSupplier allowed);

    /** 由签发时确定的业务键区分动态文件快照。与 @Bake 配合，依赖变化后重新定位。 */
    PermissionBridge snapshot(String variant, BiFunction<T, DirtyMarkTransfer, CompletionStage<DataObject>> read,
                              BooleanSupplier allowed);

    /**
     * 写入可异步准备。返回的 Supplier 是实际提交动作，仅在再次检查本次授权和参数后执行。
     * 成功提交后通知同源的所有读取桥。写入不参与烘焙。
     */
    PermissionBridge write(BiFunction<T, DataObject, CompletionStage<Supplier<DataObject>>> prepare,
                           BooleanSupplier allowed, Predicate<DataObject> accepts);

    /** 选择本存储实例提供的下一级工厂。 */
    <C extends DataStorage> BridgeFactory<C> child(String key, Class<C> type);

    /** 为本次读取声明本地源文件，监听交给本端公共文件服务。 */
    BridgeFactory<T> source(Path file);
}
