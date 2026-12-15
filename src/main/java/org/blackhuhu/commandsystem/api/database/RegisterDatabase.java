package org.blackhuhu.commandsystem.api.database;

import org.blackhuhu.commandsystem.api.database.bridge.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 注册一个实现 {@link Module} 的数据存储类。类自行定义存储结构和业务接口，
 * 可以持有任意 Java 对象。模块内部通过 {@link Module#get} 传入注册键和业务接口类型，
 * 取得已初始化的存储实例，直接调用该接口的方法。参数与返回值由业务接口自行定义。
 *
 * <p>例如代码页库可以提供接收文件名、直接返回代码页对象的 load 方法。
 * 对外提供快照的下属方法标注 {@link DataGetter}，可按需接收 {@link DirtyMarkTransfer}。
 * 需要预热的存储可标注 {@link Bake}。仅提供业务接口的存储无需声明读取方法。
 * 使用 {@link RegisterDataHandle} 标注签发方法，完整键由存储键和方法键组成。
 * {@link CommandSystemFiles} 负责文件系统，文件来源及其下属方法使用 {@link RegisterFileMethod}。
 * 数据库普通注册项无需目录，也不自动暴露文件读取能力。
 *
 * <p>自动注册按逻辑端及模块键选择 {@link org.blackhuhu.commandsystem.api.util.version.Version}
 * 胜出类。注册桥只向本端 {@link DatabaseRegistry} 主表登记一次。
 * 文件系统在主表初始化时就绪。其他业务 {@link ModuleHandle} 的归属和创建时机如下。
 * <ul>
 *     <li>客户端按需创建，每个注册键一份，供本客户端的界面和本地方法共用。</li>
 *     <li>服务端在获准的账号范围内按需创建。同一账号复用，不同账号独立。</li>
 * </ul>
 * 单人游戏的客户端和内置服务端也相互独立。需要隔离的状态应保存在实例字段中。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterDatabase {
    /** 非空白且不含冒号的数据库注册键，区分大小写。 */
    String key();

    /**
     * {@link Side#CLIENT} 只装配客户端，{@link Side#SERVER} 只装配服务端。
     * {@link Side#COMMON} 将同一个存储类分别装配在两端，双方独立持有数据，不自动同步。
     * 具体读取方法的可见范围由 {@link DataGetter#side()} 决定。
     */
    Side side();
}
