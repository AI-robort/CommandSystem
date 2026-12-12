package org.blackhuhu.commandsystem.api.html.css;

import java.util.List;
import java.util.Set;

/** 一条选择器及其共享声明块。匹配游标、当前伪类状态和层叠结果由各页面独立持有。 */
public interface CssRule {
    /** 选择器从左到右的非空片段列表，移除伪类后为空的片段用 {@code *} 表示。 */
    List<String> selector();

    /** 每一项连接相邻两个片段，数量等于 {@code selector().size() - 1}。 */
    List<CssCombinator> combinators();

    /** 旧页面的整数展示值，按 ID 数乘 100、类数乘 10 和标签数相加，超过 int 上限时饱和。 */
    int specificity();

    /** 层叠时依次比较 ID、类及伪类、标签的数量。同等优先级再比较来源层和声明顺序。 */
    Specificity exactSpecificity();

    /** 规则所需的伪类名称集合，去掉开头的冒号，无条件时为空集。 */
    Set<String> pseudoClasses();

    /** 同一逗号分组中的规则共享这一份声明块。 */
    CssExecutor executor();

    /** 三种非负计数独立保留，多个低优先级条件不会折算成高优先级条件。 */
    record Specificity(int ids, int classes, int tags) {}
}
