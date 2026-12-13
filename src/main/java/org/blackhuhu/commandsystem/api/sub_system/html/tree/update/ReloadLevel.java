package org.blackhuhu.commandsystem.api.sub_system.html.tree.update;

/**
 * 同一重载目标的三级处理职责，覆盖优先级为 STRUCTURE、STYLE、VALUE。
 * 高等级包含该目标所需的低等级工作；不同目标不能仅凭祖先关系互相消除。
 */
public enum ReloadLevel {
    /** 同步结构、成员及作用域／import 关系，兼容实例继续复用，并完成本次所需的样式与值同步。 */
    STRUCTURE,
    /** 重新匹配样式、装配受影响声明与来源绑定，再同步相应值；不无条件重建结构。 */
    STYLE,
    /** 通过已保存的 token 主动读取当前数据并按戳同步值，保留未变化的结构和绑定。 */
    VALUE
}
