package org.blackhuhu.commandsystem.api.html.css;

import org.blackhuhu.commandsystem.api.database.file_web.WebNode;

import java.util.List;

/**
 * 一份样式来源的不可变快照。外部 CSS 各自保留文件身份，页面内样式使用所在 HTML 的路径。
 * 文件版本由 {@link WebNode.Snapshot#stamp()} 提供，重载失败时仍可读取上次成功发布的规则。
 */
public interface CssRuleList {
    /** CSS 或 HTML 来源文件的规范化路径。 */
    String file();

    /** 按声明顺序排列的只读规则列表，允许为空。 */
    List<CssRule> rules();
}
