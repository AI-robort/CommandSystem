package org.blackhuhu.commandsystem.api.sub_system.html.css;

import java.util.List;
import java.util.Set;

/**
 * CSS 选择规则：保存一条选择器的有序匹配字符串、伪类状态条件，并关联共享声明块执行器。
 *
 * <p>选择器序列属于装载产物，不因遍历而移动位置；匹配游标归引擎私有状态。
 * 所属文件由外层 CssRuleList 记录，声明块内容由 CssExecutor 保存。
 */
public interface CssRule {

    /**
     * 一条选择器解析后的只读字符串序列，顺序与选择器一致，不表示多个逗号分组。
     * 单节点条件交给 CssIdentity.matches 比对，连接关系见 combinators()。
     */
    List<String> selector();

    /**
     * 选择器相邻片段间的连接关系只读列表，长度恒为 selector().size() - 1。
     * 第 i 项连接 selector 的第 i 与第 i + 1 个片段；单片段选择器返回空列表。
     */
    List<CssCombinator> combinators();

    /**
     * 历史整数优先级，保留给已有调用方；精确层叠顺序使用 {@link #exactSpecificity()}。
     * 默认解析器仍提供 id * 100 + class * 10 + tag 的展示值，超出 int 时饱和，
     * 该展示值不保证选择器数量较多时的字典序，不能用于精确排序。
     */
    int specificity();

    /**
     * 精确优先级，按 id、class 及伪类、标签数量依次比较。
     * 相同时再按规则的文件层和声明位置排序，后声明者优先。
     *
     * <p>旧实现默认保留历史整数的相对顺序；提供精确计数的实现应覆盖本方法。
     */
    default Specificity exactSpecificity() { return Specificity.fromLegacy(specificity()); }

    /**
     * 本规则使用时的伪类状态名只读集合，不为 null。
     * 名称不带冒号，例如 hover、focus；未声明伪类时为空集合，
     * 表示规则不受伪类状态限制，而不是仅在节点无状态时使用。
     *
     * <p>本集合属于规则解析产物，只描述状态条件，不保存节点当前的激活状态，
     * 不因节点状态变化而修改，也不混入执行器的声明属性表。
     * 多项状态的组合及伪类在选择器片段中的归属由后续解析、匹配契约规定，
     * 本接口不预设完整 CSS 伪类语法。
     */
    Set<String> pseudoClasses();

    /**
     * 本规则对应的声明块执行器，不为 null。
     * 多个选择器共用同一声明块时应返回同一执行器对象，不复制节点私有状态。
     */
    CssExecutor executor();

    /** 独立计数的优先级，低位类别的任意数量都不会进位到高位类别。 */
    record Specificity(int ids, int classes, int tags) implements Comparable<Specificity> {
        public Specificity {
            if (ids < 0 || classes < 0 || tags < 0) throw new IllegalArgumentException("CSS 优先级计数不能为负数");
        }

        /** 兼容旧读取入口的展示值；精确排序使用 compareTo。 */
        public int legacyValue() { return (int) Math.min(Integer.MAX_VALUE, ids * 100L + classes * 10L + tags); }

        @Override public int compareTo(Specificity other) {
            int result = Integer.compare(ids, other.ids);
            if (result == 0) result = Integer.compare(classes, other.classes);
            return result == 0 ? Integer.compare(tags, other.tags) : result;
        }

        /** 将旧整数映射为保持原整数顺序的三元组，不猜测原始选择器计数。 */
        public static Specificity fromLegacy(int value) {
            if (value < 0) throw new IllegalArgumentException("CSS 优先级不能为负数");
            return new Specificity(value / 100, value / 10 % 10, value % 10);
        }
    }
}
