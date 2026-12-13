package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree.render;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.ChildBoxes;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderBox;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.RenderStack;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;

/** 仅保存绘制期坐标快照，不回写盒子，也不参与布局。 */
public final class SimpleRenderStack implements RenderStack {
    private final Deque<Entry> entries = new ArrayDeque<>();
    private RenderArea screen = new RenderArea(0, 0, 0, 0);

    @Override public RenderBox box() { Entry entry = entries.peek(); return entry == null ? null : entry.box; }
    @Override public int originX() { Entry entry = entries.peek(); return entry == null ? 0 : entry.originX; }
    @Override public int originY() { Entry entry = entries.peek(); return entry == null ? 0 : entry.originY; }
    @Override public RenderArea frame() { Entry entry = entries.peek(); return entry == null ? null : entry.frame; }
    @Override public RenderArea window() { Entry entry = entries.peek(); return entry == null ? null : entry.window; }
    @Override public int childOriginX() { Entry entry = entries.peek(); return entry == null ? 0 : entry.childX; }
    @Override public int childOriginY() { Entry entry = entries.peek(); return entry == null ? 0 : entry.childY; }
    @Override public RenderArea clip() { Entry entry = entries.peek(); return entry == null ? screen : entry.clip; }
    @Override public boolean visible() {
        RenderArea frame = frame();
        return frame != null && RenderGeometry.visible(RenderGeometry.intersection(frame, clip()));
    }

    @Override public void reset(RenderArea screen) {
        this.screen = RenderGeometry.area(screen);
        entries.clear();
    }

    @Override public void push(RenderBox box, int originX, int originY) {
        Objects.requireNonNull(box, "box");
        RenderArea frame = RenderGeometry.translate(box.frame(), originX, originY);
        RenderArea window = null;
        RenderArea clip = clip();
        int childX = 0;
        int childY = 0;
        if (box instanceof ChildBoxes container) {
            window = RenderGeometry.translate(container.window(), originX, originY);
            if (window == null) clip = new RenderArea(clip.x(), clip.y(), 0, 0);
            else {
                clip = RenderGeometry.intersection(clip, window);
                RenderArea canvas = RenderGeometry.area(container.canvas());
                childX = Math.addExact(window.x(), canvas.x());
                childY = Math.addExact(window.y(), canvas.y());
            }
        }
        entries.push(new Entry(box, originX, originY, frame, window, childX, childY, clip));
    }

    @Override public void pop() { if (!entries.isEmpty()) entries.pop(); }

    private record Entry(RenderBox box, int originX, int originY, RenderArea frame, RenderArea window,
                         int childX, int childY, RenderArea clip) {}
}
