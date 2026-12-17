package org.blackhuhu.commandsystem.api.database;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.concurrent.CompletionStage;

/**
 * {@link RegisterDatabase} 存储类的公开数据获取方法，随所属类选择版本。
 * 方法在胜出的实例上执行，按 {@link #key()} 的路径段登记。每个终点只对应一个方法。
 * 本地调用、请求桩和网络接收端都使用具体的完整读取键，例如 {@code role:10086/health}。
 * 需要 Java 实例的逻辑留在模块内部，
 * 通过 {@link Module#get} 取用，不使用此注解导出实例。
 *
 * <p>普通业务读取只接受与 {@link Read} 或 {@link Watch} 匹配的实例方法。业务方法只声明
 * {@code (DataObject args)} 或 {@code (DataObject args, DirtyMarkTransfer dirty)}，
 * 返回 {@link DataObject} 或 {@code CompletionStage<DataObject>}。扫描时检查完整参数列表
 * 和泛型返回类型，静态方法、额外参数、原始 {@link CompletionStage} 等不匹配的声明拒绝登记。
 *
 * <p>路径参数在执行端按名称作为字符串加入业务参数快照。例如模板 {@code <id>/health}
 * 在上述调用中得到 {@code id = "10086"}。与调用方传入的字段重名时拒绝读取。
 *
 * <p>注册时使用未绑定的方法引用，例如 {@code RoleStorage::health}。函数的首参是调用时
 * 才确定的接收实例，即业务方法中的 {@code this}。服务端注册表负责校验账号绑定并选择实例，
 * 不向读取方法传入账号资料，也不在 {@code args} 中附加账号字段。
 *
 * <p>声明 {@link DirtyMarkTransfer} 末参表示支持持续监听。普通读取传入 null。
 * 非空时，数据源按本次查询的实际目标弱引用标记，同一目标按标记对象身份去重。
 * 数据源只在目标更新提交后调用 {@link DirtyMarkTransfer#markDirty()}，不得替调用方置净，
 * 也不得因为标记已脏而跳过登记。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface DataGetter {
    /**
     * 普通读取，对应实例方法 {@code read(DataObject args)}，方法名不限。
     *
     * @param <T> 读取入口所属的存储类型
     * @param <R> 同步结果 {@link DataObject} 或异步结果 {@code CompletionStage<DataObject>}
     */
    @FunctionalInterface
    interface Read<T extends Module, R> {
        R read(T storage, DataObject args);
    }

    /**
     * 支持持续监听的读取。普通读取时 {@code dirty} 为 null，非空时由存储弱引用。
     *
     * @param <T> 读取入口所属的存储类型
     * @param <R> 同步结果 {@link DataObject} 或异步结果 {@code CompletionStage<DataObject>}
     */
    @FunctionalInterface
    interface Watch<T extends Module, R> {
        R read(T storage, DataObject args, DirtyMarkTransfer dirty);
    }

    /**
     * 存储内的相对路径模板，不重复填写存储前缀。用 {@code /} 分段，区分大小写。
     * 固定段逐字匹配，{@code <name>} 匹配一个非空段，{@code <name>.detail} 提取去掉后缀的名称。
     * {@code **} 可在末段前出现一次，匹配零到多段查询键，不产生参数。
     * 空段、单点段、双点段、反斜杠、非法占位符和重复参数名均拒绝。
     * 参数名由字母、数字或下划线组成。同形模板即使参数名不同也视为冲突。
     *
     * <p>逐段优先尝试固定段、带后缀的参数（长后缀优先）、普通参数、递归段。
     * 只有完整路径才能命中。选定方法后，鉴权、参数校验或执行失败均不回退。
     */
    String key();

    /**
     * {@link Side#CLIENT} 读取客户端本地实例，{@link Side#SERVER} 只允许服务端本地读取。
     * {@link Side#COMMON} 在服务端按账号读取，客户端登记只读请求桩。即使所属存储类在
     * 两端都有实例，跨端请求也只使用服务端实例。
     * 客户端类只能声明 CLIENT，服务端类可声明 SERVER 或 COMMON，两端共用的类可声明三者。
     * 与所属类归属端不兼容的组合在注册时拒绝。
     */
    Side side();
}
