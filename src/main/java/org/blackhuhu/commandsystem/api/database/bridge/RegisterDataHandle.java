package org.blackhuhu.commandsystem.api.database.bridge;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.command.CommandFrame;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.module.Module;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 在 {@link RegisterDatabase} 胜出类中按键登记签发句柄的实例方法，继承存储的逻辑端和版本。
 * 唯一签名为 {@code DataHandle open(CommandFrame frame, DataObject request)}，方法名不限。
 * 调用者只提供完整键与请求，宿主注入本次调用帧。请求字段由各入口的协议约定。
 *
 * <p>例如存储键为 {@code entity}、方法键为 {@code selection} 时，使用
 * {@code database.open("entity:selection", request)}。实例方法核实发起方、代理关系和接收方，
 * 按桥筛选可操作目标，通过 {@link CommandFrame#database()} 取得签发工具。
 * 签发阶段仅检查权限和绑定桥，不执行桥的业务动作。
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
        DataHandle open(T storage, CommandFrame frame, DataObject request);
    }
}
