package org.blackhuhu.commandsystem.api.database;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.concurrent.CompletionStage;

/**
 * {@link RegisterDatabase} 类下属的公开数据获取方法，随所属类选择版本。
 * 注册桥以所属类的注册键和方法内部键组成完整读取键。网络接收端和请求桩均使用完整键。
 * 例如注册键 {@code role} 下的 {@code health} 对应 {@code role:health}。
 * 需要 Java 实例的逻辑留在模块内部，
 * 通过 {@link Module#get} 取用，不使用此注解导出实例。
 *
 * <p>未填写 {@link #pattern()} 的普通业务读取只接受与 {@link Read} 或 {@link Watch} 匹配的实例方法。业务方法只声明
 * {@code (DataObject args)} 或 {@code (DataObject args, DirtyMarkTransfer dirty)}，
 * 返回 {@link DataObject} 或 {@code CompletionStage<DataObject>}。扫描时检查完整参数列表
 * 和泛型返回类型，静态方法、额外参数、原始 {@link CompletionStage} 等不匹配的声明拒绝登记。
 *
 * <p>本地文件读取使用 {@link File}。注册桥为实现 {@link FileSource} 的存储按注册键
 * 登记一个文件获取方法，动态内部键是文件路径。文件快照不参与业务数据编码或网络导出。
 *
 * <p>填写 {@link #pattern()} 的本地文件处理方法声明为
 * {@code DataObject html(FileSource.Snapshot file)}，放在实现 {@link FileSource} 的存储上。
 * 例如 {@code @DataGetter(key = "html", pattern = "pages/.*[.]html", side = Side.CLIENT)}。
 * 调用 {@code database.read("pack:html", args, dirty)} 时，{@code args} 的唯一字段
 * {@code path} 指定本来源内的规范路径。每次调用仍须校验权限并向来源传递原标记。
 * 方法只处理传入的不可变快照，不读取其他可变状态。标注 {@link Bake} 后由数据库自动缓存成品。
 * {@code database.readFile("pack:pages/main.html", dirty)} 仍只返回文件原文。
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
     * 本地文件获取方法，绑定 {@link FileSource#readFile} 的未绑定方法引用。
     * 文件网只能经 {@link DatabaseRegistry#readFile} 调用它。每次都校验调用方的绑定和文件权限，
     * 传递原标记对象，不包装为业务监听的转发标记。即使所属存储在两端都有实例，也只访问本端。
     *
     * @param <T> 提供文件快照的存储类型
     */
    @FunctionalInterface
    interface File<T extends Module & FileSource> {
        /**
         * @param storage 本次已获授权的存储实例
         * @param internalKey 完整键中第一个冒号之后的全部内容
         * @param dirty 调用方原标记，文件网调用时必须非空
         * @return 同一文件版本的内容和戳
         */
        CompletionStage<FileSource.Snapshot> read(T storage, String internalKey, DirtyMarkTransfer dirty);
    }

    /** 当前存储内唯一的非空白内部键，例如 {@code health}。不重复填写所属类的注册键。 */
    String key();

    /**
     * 本来源内部文件键的 Java 正则表达式。空串保留普通业务读取。
     * 非空时登记阶段编译一次，读取、预热均用同一规则完整匹配规范内部键。
     * 只允许 CLIENT 或 SERVER 本地方法。不同处理方法可匹配同一文件，按不同 key 分开取用。
     * 空白表达式、无效正则、错误签名或跨端声明在登记时拒绝。
     */
    String pattern() default "";

    /**
     * {@link Side#CLIENT} 读取客户端本地实例，{@link Side#SERVER} 只允许服务端本地读取。
     * {@link Side#COMMON} 在服务端按账号读取，客户端登记只读请求桩。即使所属存储类在
     * 两端都有实例，跨端请求也只使用服务端实例。
     * 客户端类只能声明 CLIENT，服务端类可声明 SERVER 或 COMMON，两端共用的类可声明三者。
     * 与所属类归属端不兼容的组合在注册时拒绝。
     */
    Side side();
}
