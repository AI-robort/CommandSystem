package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree;

import org.blackhuhu.commandsystem.api.sub_system.html.css.CssRuleList;
import org.blackhuhu.commandsystem.api.sub_system.html.diff.LoadRequest;
import org.blackhuhu.commandsystem.api.sub_system.html.layout.LayoutEngine;
import org.blackhuhu.commandsystem.api.sub_system.html.register.HtmlRegister;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderRoot;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.update.*;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.css.SimpleCssEngine;
import org.blackhuhu.commandsystem.subsystem.gui_vm.html.layout.SimpleLayoutEngine;

import java.util.*;

final class PageUpdate implements HtmlUpdateFrame {
    final PageBuffer.Job job;
    final LoadRequest request;
    final HtmlRegister registry;
    private final SimpleCssEngine engine = new SimpleCssEngine();
    private int changed, depth;
    private boolean completed, incomplete;
    boolean layout;

    PageUpdate(PageBuffer.Job job, LoadRequest request, HtmlRegister registry) {
        this.job = job;
        this.request = request;
        this.registry = registry;
        layout = job.previous == null || !bounds().equals(job.previous.box().frame());
    }
    public PageBuffer.Job pending() { return job; }
    public LoadRequest request() { return request; }
    public SimpleRenderRoot root() { return job.root; }
    public RenderArea bounds() { return job.input.bounds(); }
    public int mouseX() { return job.input.x(); }
    public int mouseY() { return job.input.y(); }
    public float partialTick() { return job.input.tick(); }
    public boolean needsLayout() { return layout; }
    public SimpleCssEngine cssEngine() { return engine; }
    public boolean cssChanged() { return changed != 0; }

    public CssScope pushCss(RenderRoot owner, int index, CssRuleList rules) {
        if (completed || owner.generation() != job.generation()) throw new IllegalStateException();
        var old = job.previous == null ? null : job.previous.version.roots.get(owner.identity());
        var stamp = rules.stamp();
        boolean dirty = old == null || index >= old.cssLists().size() || !stamp.same(old.cssLists().get(index).stamp());
        engine.pushRuleList(rules);
        int level = ++depth;
        if (dirty) changed++;
        return new CssScope() {
            boolean closed, accepted;
            public Stamp version() { return stamp; }
            public boolean changed() { return dirty; }
            public void complete() { accepted = true; }
            public void close() {
                if (closed) return;
                if (depth != level) throw new IllegalStateException("CSS 栈顺序不匹配");
                engine.popRuleList(rules);
                if (dirty) changed--;
                depth--;
                closed = true;
                if (!accepted) incomplete = true;
            }
        };
    }
    public Optional<HtmlLayoutFrame> complete() {
        if (completed || depth != 0 || incomplete) throw new IllegalStateException("更新帧状态无效");
        completed = true;
        if (!layout) {
            job.seal();
            return Optional.empty();
        }
        job.layout();
        return Optional.of(new HtmlLayoutFrame() {
            private final LayoutEngine engine = new SimpleLayoutEngine(registry);
            private boolean done;
            public PageBuffer.Job pending() { return job; }
            public SimpleRenderRoot root() { return job.root; }
            public RenderArea bounds() { return PageUpdate.this.bounds(); }
            public LayoutEngine layoutEngine() { return engine; }
            public void complete() {
                if (done) throw new IllegalStateException("排布帧重复完成");
                done = true;
                job.seal();
            }
        });
    }
}
