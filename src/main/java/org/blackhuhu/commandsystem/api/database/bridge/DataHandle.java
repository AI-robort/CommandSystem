package org.blackhuhu.commandsystem.api.database.bridge;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.LocalValue;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.identity.DatabaseIdentity;

import java.util.Map;

/**
 * 某个调用者对一次申请中获准目标的访问句柄。每条桥独立保存已筛选的目标范围。
 * 句柄与桥都绑定原身份证、存储和注册版本，不能转交给其他调用方。
 * 后续操作由句柄复核原身份证，调用方无需重复传证。当前访问身份与原身份不符时拒绝访问。
 * 请求和结果均为只读快照。业务更新通过写桥提交，收到脏标记后须重新读取才能获得新快照。
 * 同端请求和返回值里的 {@link LocalValue} 保留引用身份，不得用作授权范围。
 * 关闭句柄不能收回已交付的 Java 引用，资源的有效期由所属模块管理。
 */
public interface DataHandle extends AutoCloseable {
    /** 调用方持有的数据库入口。申请和读取只需要有效的身份及对应的数据访问范围。 */
    @FunctionalInterface
    interface Access {
        /**
         * 数据库先验证身份证属于本入口的原绑定，再定位存储并调用签发方法。
         * 返回句柄前再次核验原绑定及本次签发结果。只能访问本人数据，业务参数不能改变归属。
         *
         * @param identity 数据库签发的调用方身份证
         * @param key 完整签发键，例如 {@code entity:selection}
         * @param request 该入口定义的申请数据，不能指定受信任的调用者
         * @return 含至少一条可用桥的句柄。部分目标无权时仅保留授权部分
         * @throws IllegalArgumentException 申请键或请求格式无效
         * @throws SecurityException 身份无效、与入口不符、签发结果不属于本次申请或全部目标均无权
         * @throws IllegalStateException 数据库或本次访问入口已关闭
         */
        DataHandle open(DatabaseIdentity identity, String key, DataObject request);
    }

    /**
     * 当前可用桥的只读映射。值由宿主包装，直接调用或提前保存的桥仍须逐次检查
     * 原身份证、访问范围和注册版本。已撤销的桥不能因重新登记同名键而恢复。
     */
    Map<String, DataBridge> bridges();

    /**
     * 取得该桥当前可见的只读请求范围，便于计算前确定可用目标。字段由该桥协议规定。
     * 授权发生变化时只允许收窄，新增目标须重新申请。禁止返回未授权对象的信息。
     * @throws SecurityException 该桥不可用或已无获准目标
     */
    DataObject scope(String key);

    /**
     * 按桥键投递一次数据，等同于 {@code call(key, data, null)}。
     * 与从 {@link #bridges()} 取得受控桥再调用的检查和返回值相同，不新增或取消监听。
     * @throws SecurityException 未获准使用此桥或请求越过该桥的授权范围
     * @throws IllegalStateException 句柄或访问入口已关闭
     * @see DataBridge#call
     */
    DataObject call(String key, DataObject data);

    /**
     * 返回本次桥调用的结果。非空标记只允许用于 {@link DataBridge.Watch}，
     * 由本句柄管理监听。数据源在变更提交后置脏，调用方自行安排刷新和置净。
     * 同一句柄、桥键、请求快照和标记对象的重复调用复用监听，不重复登记。
     *
     * <p>监听覆盖本次结果对应版本之后的变更。独立读取成功后激活新增监听，
     * 参与事务时延至提交后激活，并补发登记期间的变更通知。失败时只撤销本次新增监听。
     * 刷新和交付时重新核验原绑定及授权范围，失去权限的目标立即停止监听。
     *
     * @param key 当前句柄内的桥键
     * @param data 本次调用的业务数据
     * @param dirty 调用方强持有的标记，句柄仅弱引用它。null 表示单次调用
     * @return 与 {@link #call(String, DataObject)} 相同的业务数据
     * @throws UnsupportedOperationException 非空标记用于普通桥，在执行桥方法前拒绝
     * @throws SecurityException 未获准使用此桥或请求越过该桥的授权范围
     * @throws IllegalStateException 句柄或访问入口已关闭
     */
    DataObject call(String key, DataObject data, DirtyMarkTransfer dirty);

    /** 关闭、原绑定失效、全部桥撤销或所属模块释放后为 true。 */
    boolean isClosed();

    /**
     * 幂等关闭。立即使已取出的桥失效，自动解除本句柄所有桥上已激活及待激活的监听。
     * 关闭后不再转发变更，迟到的结果不得交付或重新建立监听。已开始的回调可自行结束。
     * 不清除调用方标记的脏状态，不影响其他句柄使用同一标记建立的监听。
     */
    @Override
    void close();

    /** 仅供当前 {@link RegisterDataHandle} 方法签发一次句柄，不能跨请求复用。 */
    interface Builder {
        /**
         * 绑定一条桥及其已授权的请求范围。键在本句柄内唯一，范围和绑定均须排除无权目标。
         * 数据库隔离授权范围中的可变输入，范围含本地引用或无法隔离时拒绝签发。
         */
        Builder bind(String key, DataObject scope, DataBridge bridge);

        /** 登记可通过 {@link DataHandle#call(String, DataObject, DirtyMarkTransfer)} 监听的桥。 */
        Builder bind(String key, DataObject scope, DataBridge.Watch bridge);

        /**
         * 完成签发并固定授权上限。宿主仅接收本次签发产生的句柄。
         * @throws SecurityException 没有任何可用桥
         * @throws IllegalStateException 已完成签发或签发上下文已失效
         */
        DataHandle build();
    }
}
