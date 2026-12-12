package org.blackhuhu.commandsystem.api.html.css;

import java.util.List;

/**
 * 独立 CSS 文件和页面内样式共用的解析入口。解析器无状态，可并发复用。
 * 支持标签、ID、类、伪类、逗号分组及 {@link CssCombinator} 中的四种连接关系。
 * 沿用旧页面的语法范围，跳过 {@code @media} 等规则块。
 */
@FunctionalInterface
public interface CssParser {
    /**
     * @param source 完整样式源码
     * @return 按源文件声明顺序排列的只读规则列表，分组选择器按书写顺序展开，空样式返回空列表
     * @throws NullPointerException 源码为 null
     * @throws IllegalArgumentException 规则块未闭合、选择器或声明格式非法，整份解析失败
     */
    List<CssRule> parse(String source);
}
