package org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_notification.NotificationToken;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_notification.WeakNotificationRegistry;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.LuaValue;
import org.squiddev.cobalt.LuaError;

import java.util.Map;
import java.util.function.Consumer;

/**
 * LuaValueTable —— Ref 内一个接线路径的私有状态节点。
 *
 * <p>节点保存共享 Instance、自己的业务表和直接子节点映射。同一个 Instance 可以
 * 对应多个值节点，例如 root.b.d 与 root.c.d；两者复用 D 的函数，但数据独立。
 * 同一父节点不允许重复引用同一 Instance；不同父节点分别保存自己的子节点，
 * 不能在整个 Ref 内按 Instance 合并状态。
 * 节点使用对象身份语义，不按 Instance 或文件名实现 equals/hashCode。
 *
 * <p>children 是一代状态树的固定拓扑。热更新允许替换拓扑节点，
 * 匹配路径的业务表身份及键值保留；旧帧继续持有原树。
 * children 使用 Instance 对象身份作为键；child 仅查询当前节点的直接子节点。
 *
 * <p>跨页访问使用始终为空的受控 scriptTable，已有字段赋值也进入写入口。
 * 原业务表身份保留，供内部 raw 读取。其元表 code、wiring
 * 字段由 Instance 按帧所选版本和具体值节点装载。本类不保存接线表。
 * __index 对函数返回绑定此值节点的
 * 方法入口，未命中再沿 wiring 查找。取得表或方法不入栈，实际调用才入栈。
 * 方法入口按需缓存，函数主体仍复用；参数和全部返回值按原样传递。
 * 业务表中的可调用值也须保存受控节点入口；裸闭包跨页调用会绕过节点路由。
 *
 * <p>元表路由在每次帧激活时装载，退出片段后解除；业务数据归 Ref 管理。
 * 嵌套业务表保持对象及别名身份，由受控元表追踪普通赋值和 rawset；
 * 新写入的业务数据表若携带自定义元表则明确报错，避免漏记修改。
 * Java 不得直接 rawset 业务表或脚本入口，应使用 setValue 或 Ref.env。
 * 所有 LuaTable 只在所属 Lua 线程访问。
 *
 * <p>每份私有业务状态独立维护弱引用更新订阅，粒度与本节点的数据戳一致，
 * 包括嵌套业务表及字段绑定所影响的数据，不递归广播 children 中的其他业务节点。
 * 热更新复用同一 Ref、同一 Instance 的同一业务表时须保留订阅；
 * 新建业务状态拥有独立注册表，不能按共享 Instance 合并订阅。
 *
 * <p>Lua 脚本赋值、Java 受控写入及字段绑定变化使本节点数据戳推进后，
 * 由数据更新路径自动调用 {@link #notifySubscribers()}，无变化的写入不通知。
 * 广播前须完成本次数据提交及受影响数据戳、绑定依赖的传播，
 * 不能让外部回调异常打断这些内部维护步骤。
 * 热更新涉及的数据通知须在候选状态成功发布后发出；仅更换拓扑或代码不触发数据通知。
 * 注册、广播及回调均在所属 Lua 线程执行，不自动切换线程。
 *
 * <p>系统变量仅按本节点编译版本的 systemVariables 需求建立来源订阅。
 * token 随稳定业务状态持有，首次同步及后续快照提交均在所属 Lua 线程进行；
 * 实际变化复用本节点的数据戳和通知。__command_system 及嵌套值只读。
 * 热更新保留未变订阅，移除不再需要的订阅；退休状态及关闭 Ref 不再接受更新。
 */
public interface LuaValueTable {

    /** 拥有私有状态树的 Ref，非 null。 */
    LuaRef ownerRef();

    /** 本路径使用的共享 Instance，非 null，不代表状态节点身份。 */
    LuaInstance instance();

    /** 私有业务表，非 null；仅供可信内部 raw 读取，业务写入使用 setValue。 */
    LuaTable valueTable();

    /** Lua 受控访问入口，非 null；不能使用 Java rawset 写入。 */
    LuaTable scriptTable();

    /** 本节点可见数据版本；含绑定字段的实际变化，嵌套表修改也计入，可跨线程读取刻度。 */
    long valueStamp();

    /** 所属 Lua 线程的业务数据读取，显式字段绑定优先，不走函数或导入别名回退。 */
    LuaValue getValue(LuaValue key);

    /**
     * 当前节点显式字段绑定的只读快照，键为本节点的字面业务字段名。
     * 所属 Lua 线程读取；未绑定字段仍属于当前节点，不共享整个 Ref。
     */
    default Map<String, Binding> bindings() { return Map.of(); }

    /** 本代直接子节点的不可变映射，按 Instance 对象身份查询；同一父节点的键不能重复。 */
    Map<LuaInstance, LuaValueTable> children();

    /** 按非 null 的 Instance 对象身份查询直接子节点，未接线返回 null；不递归搜索或回退到其他栈帧。 */
    LuaValueTable child(LuaInstance instance);

    /**
     * 登记本业务状态的更新函数，返回本次订阅独有的更新身份证。
     *
     * <p>只登记，不立即执行 listener；首次同步由调用方安排。
     * 每次登记独立生效，即使传入同一个 listener，也分别通知。
     * 身份证强持有 listener，业务状态仅弱持有身份证，不另行强持有 listener。
     * 调用方须在需要通知期间持续强持有返回值；弱引用被 GC 清除后不再通知，
     * 失效条目由内部注册表维护，不保证放弃身份证后立即停止通知。
     *
     * <p>listener 接收代表本业务状态的非 null 值节点，可在回调中读取当前值及数据戳。
     * 热更新后参数可以是复用同一业务表的新拓扑节点，不保证与登记时的节点对象相同。
     * 该参数是实时访问入口，不是数据快照，不能交给其他线程读取 Lua 数据。
     * 返回身份证的 get 也定位这份业务状态当前有效的值节点，不缓存最后一次通知参数。
     * HTML 消费者在回调中登记受影响目标，数据更新帧再于所属 Lua 线程主动取数并核对值戳。
     *
     * @param listener 本业务状态更新后的处理函数，非 null
     * @return 本次订阅的生命周期凭证，非 null
     * @throws NullPointerException listener 为 null
     * @throws IllegalStateException 访问线程错误，或所属 Ref 已关闭／销毁
     */
    NotificationToken<LuaValueTable> subscribe(Consumer<? super LuaValueTable> listener);

    /**
     * 在所属 Lua 线程同步通知本业务状态中本轮仍有效的全部订阅。
     *
     * <p>数据更新路径在提交变化后调用本方法，调用方也可显式广播。
     * 本方法本身不写入业务值、不推进数据戳，也不检查是否发生变化；
     * 每次正常进入都发起一轮广播，不自动合并多次调用。
     * 各身份证的 {@link NotificationToken#update(Object)} 接收同一个非 null
     * {@code LuaValueTable} 上下文，其 Ref、Instance 和业务表须与本业务状态一致。
     *
     * <p>本轮只通知开始时已登记且轮到它时弱引用尚未被清除的身份证，
     * 不保证订阅之间的调用顺序；回调内新增订阅从下一轮开始参与。
     * 同一业务状态禁止重入广播，包括通过热更新前后的不同拓扑节点重入。
     * 回调不得通过直接或间接写入再次触发本业务状态的同步通知；
     * 此类回写应安排在本轮结束后的 Lua 线程任务中。
     *
     * <p>某项回调抛出 RuntimeException 时继续通知其余有效项，结束后抛出首个异常，
     * 其他不同的异常对象按注册表契约作为 suppressed 保留；Error 立即中止并传播。
     * 通知失败不回滚已经提交的业务值、数据戳或绑定状态。
     *
     * @throws IllegalStateException 访问线程错误、所属 Ref 已关闭／销毁，或同一业务状态正在广播
     * @throws RuntimeException 本轮至少一个回调失败
     * @see WeakNotificationRegistry#notifySubscribers(Object)
     */
    void notifySubscribers();

    /**
     * 所属 Lua 线程的受控写入，实际变化提交并推进值戳后自动通知。
     * 相同值、缺失字段写 nil 不推进值戳，也不触发通知。
     */
    void setValue(LuaValue key, LuaValue value) throws LuaError;

    /**
     * 在所属 Lua 线程的帧间边界原子替换全部字段绑定；空表表示全部解绑。
     * 相同映射为 no-op；校验失败保留原绑定、业务值和版本。
     *
     * <p>来源须为同一 Runtime 的存活 Ref，路径按来源 Ref 当前根状态解析，
     * 支持字段及正整数索引，如 count、player.gold、items[1].amount。
     * 路径是可写地址，不能为调用或运算表达式；中间对象须为数据表，不自动补表。
     * 允许多级字段绑定但拒绝循环。值直接经受控 Lua 数据入口读取和写入，
     * 不经过字符串／Java 集合转换，不以帧轮询复制两份业务值。
     *
     * <p>绑定后来源值优先，包含 nil／false／0；默认值不写回来源。
     * 本节点原私有字段保留但不参与绑定期间的读写，解绑后恢复该私有值。
     * 整表替换及嵌套写入都须跟进正确来源，真实变化才推进相关数据戳。
     * 无效／已关闭来源明确报错，不能静默退回默认值或复活旧绑定。
     *
     * @throws IllegalArgumentException 非法字段、路径、跨 Runtime 或循环绑定
     * @throws IllegalStateException 线程／阶段错误，或节点／来源不再可用
     */
    default void replaceBindings(Map<String, Binding> bindings) {
        if (!java.util.Objects.requireNonNull(bindings, "bindings").isEmpty()) {
            throw new UnsupportedOperationException("该值节点未实现字段绑定");
        }
    }

    /**
     * 同一 Lua 线程任务中比较本节点版本并写入；过期返回 false，相同值成功但不推进戳。
     * expected 须来自同一业务状态，不能仅凭相等刻度跨节点比较。
     * 实际变化的通知规则同 setValue；版本不符或写入无变化时不通知。
     */
    boolean setIfStamp(long expected, LuaValue key, LuaValue value) throws LuaError;

    /** 来源身份及路径；路径相对 source 当前根状态，目标业务节点不在构造时固定。 */
    record Binding(LuaRef source, String path) {
        public Binding {
            java.util.Objects.requireNonNull(source, "source");
            path = java.util.Objects.requireNonNull(path, "path").trim();
            if (path.isEmpty()) throw new IllegalArgumentException("绑定路径不能为空");
        }
    }
}
