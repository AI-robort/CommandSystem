package org.blackhuhu.commandsystem.api.sub_system.html.css;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * CSS 匹配引擎：维护规则列表栈与身份栈，为入栈的身份匹配规则并层叠出生效声明。
 * 节点激活状态由宿主传入，生效声明由宿主发布，引擎只负责按上下文匹配规则。
 *
 * <p>两个栈都是引擎实例的私有遍历状态，同一引擎不能被多次遍历交错使用；
 * 规则列表、规则与声明块可在多个引擎间共享。本引擎不承担文件解析、
 * 实际绘制或 layout，不直接修改树结构，也不对外暴露可变栈。
 *
 * <p>遍历约定：宿主按树的深度优先顺序推进，进入节点时先压入该节点引入的
 * 规则列表（如组件 HTML 自身样式及其引用文件），再压入节点身份；
 * 退出时按相反顺序弹出。两个栈各自后进先出，弹出必须与压入成对，
 * 并按对象身份对应，不能以相同的路径、tag、id、class 或规则内容替代。
 *
 * <p>匹配算法采用自右向左：先用 selector 最后一个片段比对目标身份，
 * 再按 combinators 自右向左比对其余片段。CHILD 只检查直接父节点；
 * DESCENDANT 沿 CssIdentity.parent() 向上查找任一命中祖先；
 * ADJACENT_SIBLING 只检查 parent().children() 中位于目标之前最近的元素兄弟；
 * GENERAL_SIBLING 查找之前的任一元素兄弟。DESCENDANT 与 GENERAL_SIBLING
 * 在后续片段失败时须回溯到更远的候选继续尝试，不能只取最近命中。
 * 单片段比对一律交给 CssIdentity.matches，引擎不解析片段字符串。
 *
 * <p>层叠顺序：命中规则先按 specificity 升序，同优先级按规则列表在栈中的
 * 压入顺序、再按规则在文件中的声明顺序排列，后者覆盖前者的同名键。
 * 伪类不参与选择器匹配，由层叠阶段按宿主传入的状态筛选 pseudoClasses()，
 * 使状态变化只需重算层叠而不必重新匹配选择器。
 */
public interface CssEngine {

    /**
     * 当前规则列表栈的只读快照，按压入顺序排列（栈底在前）。
     * 后续压栈、弹栈不改变已返回的列表；栈空时返回空列表。
     */
    List<CssRuleList> ruleLists();

    /**
     * 当前规则列表栈顶，即最近压入且尚未弹出的规则列表；栈空时返回 null。
     * 返回原对象，不复制规则列表或整个栈；本查询不修改栈、匹配状态或修改戳。
     */
    CssRuleList currentRuleList();

    /**
     * 当前身份栈顶，即最近压入且尚未弹出的身份；栈空时返回 null。
     * 本查询不修改栈、匹配进度或身份数据。
     */
    CssIdentity currentIdentity();

    /**
     * 判断一条规则的选择器是否命中目标身份，按类注释的自右向左算法执行。
     * 本方法是纯查询：不检查伪类、不读写引擎的栈，不修改规则、身份或修改戳。
     *
     * @param rule     待匹配的规则，不为 null
     * @param identity 作为选择器主体（最右片段）的身份，不为 null
     * @return 全部片段及连接关系都满足时返回 true；不参与选择的身份返回 false
     */
    boolean matches(CssRule rule, CssIdentity identity);

    /**
     * 压入一个规则列表，使其对之后压入的身份生效，直至对应弹出。
     * 已在栈中的同一对象再次压入视为新的一层，弹出时逐层对应。
     *
     * @param ruleList 待压入的规则列表，不为 null
     */
    void pushRuleList(CssRuleList ruleList);

    /**
     * 弹出栈顶规则列表，已发布到身份的声明不因此撤销。
     *
     * @param ruleList 期望的栈顶对象，用于校验成对关系，不为 null
     * @throws IllegalStateException 栈空或栈顶不是该对象时抛出
     */
    void popRuleList(CssRuleList ruleList);

    /**
     * 当前栈顶身份命中的规则只读快照，已按层叠顺序排列（后者覆盖前者），
     * 未经伪类筛选；宿主可保存后在状态变化时交给 cascade 重算而不必重新匹配。
     * 栈空或栈顶身份不参与选择时返回空列表。
     */
    List<CssRule> matchedRules();

    /**
     * 压入一个身份：用当前规则列表栈中的全部规则匹配该身份，并按宿主传入的
     * 状态层叠出生效声明返回。引擎只负责匹配与层叠，不向身份发布数据、
     * 不推进身份的修改戳，结果由宿主自行发布。
     * 不参与选择的身份（虚拟根、文本，tag() 为空）同样入栈以保持成对，但不匹配，返回空表。
     * 压入的身份应是栈顶身份的子节点（栈空时为树根），否则匹配结果无定义。
     *
     * @param identity 待压入的身份，不为 null
     * @param states   宿主传入的节点当前激活状态（如 hover、focus），不为 null
     * @return 层叠后的生效声明只读快照，值保留声明原文；无命中时为空表
     */
    Map<String, String> pushIdentity(CssIdentity identity, Set<String> states);

    /**
     * 弹出栈顶身份，不清除该身份已发布的声明。
     *
     * @param identity 期望的栈顶对象，用于校验成对关系，不为 null
     * @throws IllegalStateException 栈空或栈顶不是该对象时抛出
     */
    void popIdentity(CssIdentity identity);

    /** 清空规则列表栈与身份栈，不修改规则列表本身，也不清除身份已发布的声明。 */
    void reset();

    /**
     * 按状态对已排序的命中规则做层叠：跳过 pseudoClasses() 未被 states 全部包含的规则，
     * 其余规则的执行器声明按列表顺序合并，后者覆盖前者的同名键。纯函数，不读写引擎栈。
     *
     * @param matchedRules 按层叠顺序排列的命中规则，通常来自 matchedRules()，不为 null
     * @param states       节点当前激活状态，不为 null
     * @return 生效声明只读快照
     */
    Map<String, String> cascade(List<CssRule> matchedRules, Set<String> states);
}
