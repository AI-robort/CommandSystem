package org.blackhuhu.commandsystem.api.database.bridge;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.JavaValue;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;

/**
 * 句柄内的一条业务通道。桥键及其协议决定请求字段、业务含义、可能产生的修改和结果字段。
 * 数据库不解析操作类型。桥只处理本桥已获准的目标，不接受业务字段覆盖身份、目标或授权。
 * 同一逻辑端的参数和返回值可包含原始 {@link JavaValue}。桥只向获准的调用者交付原引用，
 * 不从引用推断身份或放宽授权。跨端或持久化时，编解码器写出已声明自动转换的值并跳过其余原始 Java 引用。
 * 授权范围仍禁止包含任何本地引用，能编码不代表已获授权。
 *
 * <p>桥负责检查字段类型、范围和实际业务约束。例如移动桥根据服务端位置、时间与移动能力
 * 校验位移，不能采信请求中的速度上限。独立读取只访问已发布数据。业务更新由获授权的
 * 写桥从当前事务视图生成并暂存新快照。调用方构造或返回快照不会自动写回。
 * 提交成功后才发布状态、触发外部动作或通知监听者。失败保留原值。已交付的同一数据对象可由持有者直接写入，受管存储和授权依据单独隔离。
 */
@FunctionalInterface
public interface DataBridge {
    /**
     * @param data 本次桥调用的业务数据，与申请句柄时的请求分开
     * @return 可交付的业务数据，不套指令回执。无需返回字段时给出空对象，禁止返回 null
     * @throws SecurityException 来源或目标已无权使用此桥
     * @throws IllegalArgumentException 输入违反本桥协议或业务约束
     * @throws IllegalStateException 句柄或访问入口已关闭，或试图在写事务外暂存修改
     */
    DataObject call(DataObject data);

    /**
     * 仅可安全重复调用的桥可声明此签名。宿主仍向调用者提供相同的 {@link DataBridge}。
     * {@link DataHandle#call(String, DataObject, DirtyMarkTransfer)} 传入非空标记时，
     * 桥收到由句柄管理、可独立撤销的本地标记。单次调用传 null。
     * 数据源按实际目标登记弱监听，变更提交并释放写锁后置脏，不替调用方置净。
     * 返回对象、旧字段及解码结果均不保证一直有效。收到通知后调用方应通过原句柄重新读取，
     * 用新结果替换缓存。刷新必须重新检查授权，不能重放业务修改。
     */
    @FunctionalInterface
    interface Watch {
        /** @return 本次获准交付的业务数据，非 null */
        DataObject call(DataObject data, DirtyMarkTransfer dirty);
    }
}
