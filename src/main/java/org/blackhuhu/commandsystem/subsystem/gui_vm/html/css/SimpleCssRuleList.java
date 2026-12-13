package org.blackhuhu.commandsystem.subsystem.gui_vm.html.css;

import org.blackhuhu.commandsystem.api.sub_system.html.css.CssRule;
import org.blackhuhu.commandsystem.api.sub_system.html.css.CssRuleList;
import org.blackhuhu.commandsystem.api.sub_system.html.file.CssFileDetail;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_notification.NotificationToken;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.Publication;

import java.util.List;
import java.util.Objects;

/** 一份已解析的样式表。文件网只比较规则内容，匹配状态由页面保管。 */
public record SimpleCssRuleList(String file, List<CssRule> rules, Stamp stamp,
                                Publication<CssRuleList> updates) implements CssRuleList, CssFileDetail {
    @Override public List<CssRuleList> cssRuleLists() { return List.of(this); }
    @Override public Stamp cssStamp() { return stamp; }
    public SimpleCssRuleList(String file, List<CssRule> rules) {
        this(file, rules, Publication.revision(), new Publication<>());
        updates.select(this);
    }
    @Override public NotificationToken<CssRuleList> subscribe(java.util.function.Consumer<? super CssRuleList> listener) {
        return updates.subscribe(listener);
    }
    @Override public void notifySubscribers() { updates.broadcast(); }

    public SimpleCssRuleList {
        Objects.requireNonNull(file, "file");
        rules = List.copyOf(rules);
    }
}
