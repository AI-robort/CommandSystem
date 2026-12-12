package org.blackhuhu.commandsystem.subsystem.html.css;

import org.blackhuhu.commandsystem.api.html.css.CssRule;
import org.blackhuhu.commandsystem.api.html.css.CssRuleList;

import java.util.List;
import java.util.Objects;

/** 一份已解析的样式表。文件网只比较规则内容，匹配状态由页面保管。 */
public record SimpleCssRuleList(String file, List<CssRule> rules) implements CssRuleList {
    public SimpleCssRuleList {
        Objects.requireNonNull(file, "file");
        rules = List.copyOf(rules);
    }
}
