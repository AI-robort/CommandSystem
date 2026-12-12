package org.blackhuhu.commandsystem.api.html.css;

/** 相邻选择器片段的连接关系。兄弟关系只计算元素，跳过文本节点。 */
public enum CssCombinator {
    /** 空格，匹配任一祖先。 */
    DESCENDANT,
    /** {@code >}，匹配直接父元素。 */
    CHILD,
    /** {@code +}，匹配前一个元素兄弟。 */
    ADJACENT_SIBLING,
    /** {@code ~}，匹配此前任一元素兄弟。 */
    GENERAL_SIBLING
}
