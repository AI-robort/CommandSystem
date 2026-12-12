package org.blackhuhu.commandsystem.api.html.css;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 一次页面遍历使用一个匹配引擎。进入作用域时压入样式来源，进入节点时压入身份，
 * 离开时按相反顺序弹出。两种栈均按对象身份校验，栈顶不对应时抛出 IllegalStateException。
 * 规则和声明块可在页面间共享，遍历状态仅供当前线程使用。
 */
public interface CssEngine {
    /** 按压入顺序返回当前样式来源的只读快照。 */
    List<CssRuleList> ruleLists();

    /** 最近压入的样式来源，栈空返回 null。 */
    CssRuleList currentRuleList();

    /** 当前节点身份，栈空返回 null。 */
    CssIdentity currentIdentity();

    /** 沿真实的父子和兄弟关系匹配选择器。忽略伪类，不修改两个栈。 */
    boolean matches(CssRule rule, CssIdentity identity);

    /** 固定本次遍历使用的规则快照，之后进入的节点可见。 */
    void pushRuleList(CssRuleList ruleList);

    void popRuleList(CssRuleList ruleList);

    /**
     * 栈顶身份命中的全部规则，包括伪类当前未激活的规则。栈空时返回空列表。
     * 按精确优先级、样式来源层次、文件声明顺序从低到高排列。结果为只读快照。
     */
    List<CssRule> matchedRules();

    /** 进入节点并返回其生效声明，不改写身份自身的执行器或版本戳。 */
    Map<String, String> pushIdentity(CssIdentity identity, Set<String> states);

    void popIdentity(CssIdentity identity);

    /** 结束或放弃一次遍历，释放规则和节点引用。 */
    void reset();

    /** 按给定顺序合并满足全部伪类条件的规则，后者覆盖前者。状态变化时可直接复用命中规则。 */
    Map<String, String> cascade(List<CssRule> matchedRules, Set<String> states);
}
