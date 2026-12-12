package org.blackhuhu.commandsystem.api.html.file;

/**
 * 五个模块各自的内容特征。导入保留声明顺序，忽略行号和语法排版。
 * 样式与脚本分别按原文计算。模板包含全部子级，属性顺序不影响结果。
 * 参数按字段名集合比较，忽略顺序和排版，未声明与空名单等价。
 */
public record FileFeatures(ContentFeature imports, ContentFeature css, ContentFeature lua,
                           ContentFeature template, ContentFeature parameters) {}
