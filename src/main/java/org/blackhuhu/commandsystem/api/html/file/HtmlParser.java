package org.blackhuhu.commandsystem.api.html.file;

/**
 * 将一份 HTML 源码解析成可供文件网共享的只读快照。解析器无状态，可并发复用。
 * 只读取当前文件。依赖由文件网解析，组件、分域监听和 Lua 实例由页面装载时绑定。
 *
 * <p>顶层允许多个 {@code <import>}，必须有且仅有一个 {@code <template>}。
 * {@code <style>}（兼容 {@code <css>}）、{@code <lua>} 和 {@code <parameters>}
 * 各至多一个。保留样式和脚本原文，包括 Lua 比较表达式中的尖括号。
 * 忽略文件头 BOM、顶层空白和注释。
 */
@FunctionalInterface
public interface HtmlParser {
    /**
     * @param path 文件网提供的源路径，用于模板身份和错误定位
     * @param source 完整源码
     * @return 本次解析的完整快照。失败时不发布部分内容
     * @throws NullPointerException 任一参数为 null
     * @throws IllegalArgumentException 路径为空白或包含模板分隔符 {@code ::}，模块、导入、
     *         参数声明或模板结构非法。诊断须包含路径，位置可用时附带行号
     */
    ParsedFile parse(String path, String source);
}
