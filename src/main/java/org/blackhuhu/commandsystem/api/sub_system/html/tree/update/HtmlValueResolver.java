package org.blackhuhu.commandsystem.api.sub_system.html.tree.update;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderNode;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderRoot;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.ValueSource;

/** 在更新帧中绑定活动来源。封存前由来源所属线程取得值快照，不向绘制线程交付活动来源。 */
@FunctionalInterface
public interface HtmlValueResolver {
    ValueSource resolve(RenderRoot root, RenderNode node, String key, String expression);
}
