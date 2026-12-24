package org.blackhuhu.commandsystem.subsystem.html.tree;

import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderArea;
import org.blackhuhu.commandsystem.api.subsystem.html.render.VirtualNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlRef;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 正序绘制和反序命中只读同一批节点，不在绘制时重新取文件、匹配样式或查注册表。 */
final class PageView implements HtmlRef.View {
    final RenderArea viewport;
    final List<PageNode> paint;
    final Map<Long, PageNode> byId;
    private final List<VirtualNode> roots;

    PageView(LayoutFrame layout, PageView previous) {
        viewport = layout.viewport;
        var order = new ArrayList<PageNode>();
        roots = layout.arrange(previous).stream().<VirtualNode>map(box ->
                new PageNode(box, null, viewport, order)).toList();
        paint = List.copyOf(order);
        var index = new HashMap<Long, PageNode>();
        for (var node : paint) index.put(node.getInstanceId(), node);
        byId = Map.copyOf(index);
    }

    @Override public List<VirtualNode> getRoots() { return roots; }

    @Override public Optional<VirtualNode> hitTest(int x, int y) { return Optional.ofNullable(hit(x, y)); }

    PageNode hit(int x, int y) {
        for (int i = paint.size() - 1; i >= 0; i--) {
            var node = paint.get(i);
            var visible = node.getVisibleArea();
            if (x >= visible.x() && y >= visible.y()
                    && x < visible.x() + visible.w() && y < visible.y() + visible.h()) return node;
        }
        return null;
    }

    Set<Long> hover(int x, int y) {
        var result = new HashSet<Long>();
        for (var node = hit(x, y); node != null; node = node.parent) result.add(node.getInstanceId());
        return Set.copyOf(result);
    }

    void draw(RenderFrame frame) {
        var graphics = frame.getGuiGraphics();
        for (var node : paint) {
            var clip = node.getVisibleArea();
            if (clip.w() == 0 || clip.h() == 0 || node.getRenderMethods().isEmpty()) continue;
            graphics.enableScissor(clip.x(), clip.y(), clip.x() + clip.w(), clip.y() + clip.h());
            try {
                for (var function : node.getRenderMethods()) function.render(frame, node, node.getScreenArea());
            } finally {
                graphics.disableScissor();
            }
        }
    }
}
