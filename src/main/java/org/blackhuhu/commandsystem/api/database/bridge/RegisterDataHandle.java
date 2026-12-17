package org.blackhuhu.commandsystem.api.database.bridge;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.identity.DatabaseIdentity;
import org.blackhuhu.commandsystem.api.module.Module;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 在 {@link RegisterDatabase} 胜出类中按键登记签发句柄的实例方法，继承存储的逻辑端和版本。
 * 唯一签名为 {@code DataHandle open(DatabaseIdentity identity, DataObject request, DataHandle.Builder builder)}，
 * 方法名不限。数据库传入已核验的身份证、隔离的申请数据和本次专用的一次性构建器。
 *
 * <p>例如存储键为 {@code entity}、方法键为 {@code selection} 时，使用
 * {@code database.open(identity, "entity:selection", request)}。存储仅在本人数据中筛选目标，
 * 按桥绑定范围并返回 {@link DataHandle.Builder#build()} 的结果。方法返回或抛错后构建器失效。
 * 签发方法会在访问和提交时复用以核实归属，不能产生业务副作用。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface RegisterDataHandle {
    /** 存储内唯一的固定键，区分大小写，非空白且不含冒号。 */
    String key();

    /**
     * 手工登记用的未绑定实例方法，与注解登记共用 {@link DatabaseRegistry.WithHandles}。
     * 首参对应实例方法的接收对象，由宿主按当前逻辑端和账号选择。
     *
     * @param <T> 所属存储类型
     */
    @FunctionalInterface
    interface Factory<T extends Module> {
        /** 仅宿主调用。返回当前申请的非空、已授权句柄。 */
        DataHandle open(T storage, DatabaseIdentity identity, DataObject request, DataHandle.Builder builder);
    }
}
