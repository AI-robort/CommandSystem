package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderRoot;

import java.util.function.Consumer;

/** 只随游戏检查器加载，统计更新阶段的绑定求值、模板匹配和整页排布。 */
public final class UpdateCounts {
    private UpdateCounts() {}
    public static void verify(RenderRoot root, String kind, int expected, int layouts, Consumer<String> log) {
        var version = ((SimpleRenderRoot) root).version;
        var result = "HTML_INCREMENTAL " + kind + " nodes=" + version.nodes.size()
                + " visits=" + version.visits + " matched=" + version.matches + " layouts=" + version.layouts;
        if (version.nodes.size() < 512 || version.visits != expected || version.matches != 0
                || layouts >= 0 && version.layouts != layouts) throw new AssertionError(result);
        log.accept(result);
    }
}
