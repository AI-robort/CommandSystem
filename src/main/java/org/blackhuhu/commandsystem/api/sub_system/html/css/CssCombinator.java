package org.blackhuhu.commandsystem.api.sub_system.html.css;

/**
 * 选择器相邻两个匹配片段之间的连接关系。
 *
 * <p>祖先关系沿 CssIdentity.parent() 判定；兄弟关系通过 parent().children()
 * 取得同父身份列表，按对象身份定位自身后向前查找。兄弟连接只计
 * 参与选择的元素身份（tag() 非空），文本等身份在计数时跳过。
 */
public enum CssCombinator {

    /** 后代连接（空格）：左侧片段须命中右侧节点的任一祖先。 */
    DESCENDANT,

    /** 子代连接（&gt;）：左侧片段须命中右侧节点的直接父节点。 */
    CHILD,

    /** 相邻兄弟连接（+）：左侧片段须命中右侧节点之前最近的一个元素兄弟。 */
    ADJACENT_SIBLING,

    /** 通用兄弟连接（~）：左侧片段须命中右侧节点之前的任一元素兄弟。 */
    GENERAL_SIBLING
}
