package org.blackhuhu.commandsystem.subsystem.gui_vm.html.css;

import org.blackhuhu.commandsystem.api.sub_system.html.css.CssCombinator;
import org.blackhuhu.commandsystem.api.sub_system.html.css.CssExecutor;
import org.blackhuhu.commandsystem.api.sub_system.html.css.CssRule;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 同时保存三项精确计数，展示值兼容旧页面的整数权重。 */
public record SimpleCssRule(List<String> selector, List<CssCombinator> combinators,
                            Specificity exactSpecificity, Set<String> pseudoClasses,
                            CssExecutor executor) implements CssRule {
    public SimpleCssRule {
        selector = List.copyOf(selector);
        combinators = List.copyOf(combinators);
        pseudoClasses = Set.copyOf(pseudoClasses);
        Objects.requireNonNull(executor, "executor");
        Objects.requireNonNull(exactSpecificity, "exactSpecificity");
        if (selector.isEmpty() || selector.stream().anyMatch(String::isBlank)
                || combinators.size() != selector.size() - 1) {
            throw new IllegalArgumentException("CSS 选择器片段或连接关系无效");
        }
        if (exactSpecificity.ids() < 0 || exactSpecificity.classes() < 0 || exactSpecificity.tags() < 0) {
            throw new IllegalArgumentException("CSS 优先级计数不能为负数");
        }
    }

    @Override
    public int specificity() {
        return (int) Math.min(Integer.MAX_VALUE, exactSpecificity.ids() * 100L
                + exactSpecificity.classes() * 10L + exactSpecificity.tags());
    }
}
