package org.blackhuhu.commandsystem.api.sub_system.html.tree;

/**
 * 节点状态词表：全系统唯一的激活状态枚举，状态不靠自定义字符串表达。
 *
 * <p>{@link #DEFAULT} 不是可写入节点的状态，只表示旧声明中的"无状态限定"。
 * 新绘制项使用 RenderCondition.ALWAYS；其余常量是真正可激活的状态，事件分发只能写入这里
 * 列出的值，{@link RenderNode#states()} 永远不会包含 {@code DEFAULT}。
 *
 * <p><b>顺序即层序</b>：每个常量带一个固定的 {@linkplain #order() 顺序号}，多个
 * 状态同时激活时，命中的绘制项按顺序号升序执行——号小的先画（在下层），号大的
 * 后画（在上层）。顺序号只在同类常量之间比较，不与其他层位混用。
 *
 * <p>新增状态在此加常量并给定顺序号，不在外部扩展字符串；CSS 侧按常量名的小写
 * 形式对应伪类名（{@code hover} / {@code focus} / {@code active} / …）。
 */
public enum NodeState {

    /** 旧声明的无状态限定标记；节点状态集和 RenderCondition.requiredStates 不含本项。 */
    DEFAULT(0),

    /** 指针悬停。 */
    HOVER(1),

    /** 拥有焦点。 */
    FOCUS(2),

    /** 按下未释放。 */
    ACTIVE(3),

    /** 已勾选。 */
    CHECKED(4),

    /** 不可交互（最后叠一层，压住其余状态效果）。 */
    DISABLED(5);

    private final int order;

    NodeState(int order) {
        this.order = order;
    }

    /**
     * 同时激活时的绘制顺序：数值小的先执行（画在下层），数值大的后执行（画在上层）。
     * 各常量的顺序号互不相同，不参与数值大小的语义解释。
     */
    public int order() {
        return order;
    }
}
