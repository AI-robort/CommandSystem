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
 * {@link RegisterDatabase} 存储或 {@link RegisterFileMethod} 下属模块的公开数据获取方法，随所属类选择版本。
 * 文件根以直属文件来源的键为前缀，根内子模块沿用该前缀。普通业务以前缀对应的存储为根。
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
 * <p>注册桥为文件系统直属的 {@link FileSource} 按来源键登记一个 {@link File} 入口。
 * 内部键是相对于该来源的文件路径。原文读取覆盖下级文件，无需逐个声明处理方法。
 * 文件快照对象不作为 COMMON 业务结果导出。
 *
 * <p>路径参数在执行端按名称作为字符串加入业务参数快照。例如模板 {@code <id>/health}
 * 在上述调用中得到 {@code id = "10086"}。与调用方传入的字段重名时拒绝读取。
 *
 * <p>本地文件处理方法由签名识别，声明为
 * {@code DataObject html(FileSource.Snapshot file)}，放在实现 {@link FileSource} 的文件根
 * 或 {@link FileModule} 的下属模块上。子模块由所属文件根提供文件快照。
 * 例如 {@code @DataGetter(key = "pages/<name>.html", side = Side.CLIENT)}。
 * 调用 {@code database.read("CustomGuiSetting:pages/main.html", empty, dirty)} 时传空参数对象，
 * 冒号后的具体路径即来源内的规范文件键。仅限 CLIENT 或 SERVER 本地方法。
 * 每次调用均须按声明的逻辑端分派，并向来源传递原标记。读取文件本身不检查 import 权限。
 * 方法只处理传入的不可变快照，不读取其他可变状态。标注 {@link Bake} 后由数据库自动缓存成品。
 * {@code database.readFile("CustomGuiSetting:pages/main.html", dirty)} 仍只返回文件原文。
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
     * 文件网只能经 {@link DatabaseRegistry#readFile} 调用它。每次都核对来源路径和当前绑定，
     * 调用本端来源时传递原标记对象，不包装为业务监听的转发标记。客户端控制包来源通过
     * {@link org.blackhuhu.commandsystem.api.sub_system.control_pack.transfer.ControlPackTransfer}
     * 取得公开文件，原标记保留在本端。远端不直接调用此方法或客户端的文件处理方法。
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

    /**
     * 存储内的相对路径模板，不重复填写存储前缀。用 {@code /} 分段，区分大小写。
     * 接收 {@link FileSource.Snapshot} 的文件方法从本项在文件根内的相对目录起算。
     * 根上的模板直接匹配冒号后的路径，磁盘根名不参与匹配。下属项自动继承各层目录，
     * 无需在模板重复声明。普通业务查询的键始终从存储前缀后起算。
     * 固定段逐字匹配，{@code <name>} 匹配一个非空段，{@code <name>.html} 提取去掉后缀的名称。
     * {@code **} 可在末段前出现一次，匹配零到多级目录，不产生参数。
     * 空段、点段、父目录、反斜杠、非法占位符和重复参数名均拒绝。
     * 参数名由字母、数字或下划线组成。同形模板即使参数名不同也视为冲突。
     *
     * <p>逐段优先尝试固定段、带后缀的参数（长后缀优先）、普通参数、递归目录。
     * 只有完整路径才能命中。选定方法后，鉴权、参数校验或执行失败均不回退。
     */
    String key();

    /**
     * {@link Side#CLIENT} 读取客户端本地实例，{@link Side#SERVER} 只允许服务端本地读取。
     * {@link Side#COMMON} 在服务端按账号读取，客户端登记只读请求桩。即使所属存储类在
     * 两端都有实例，跨端请求也只使用服务端实例。
     * 客户端类只能声明 CLIENT，服务端类可声明 SERVER 或 COMMON，两端共用的类可声明三者。
     * 下属方法按直接声明它的类校验归属端。文件处理方法只允许 CLIENT 或 SERVER。
     * 与所属类归属端不兼容的组合在注册时拒绝。
     */
    Side side();
}
