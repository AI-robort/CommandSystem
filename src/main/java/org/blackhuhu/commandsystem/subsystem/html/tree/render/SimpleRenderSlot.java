package org.blackhuhu.commandsystem.subsystem.html.tree.render;

import org.blackhuhu.commandsystem.api.html.tree.data.ValueSource;
import org.blackhuhu.commandsystem.api.html.tree.render.RenderCondition;
import org.blackhuhu.commandsystem.api.html.tree.render.RenderMethod;
import org.blackhuhu.commandsystem.api.html.tree.render.RenderSlot;
import org.blackhuhu.commandsystem.api.html.tree.render.SlotDraft;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

/** 节点更新时与来源一起发布的一项绘制绑定。 */
public final class SimpleRenderSlot implements RenderSlot {
    private final SlotDraft draft;
    private final int priority;
    private final RenderMethod method;
    private final ValueSource source;
    private final Stamp applied;

    public SimpleRenderSlot(SlotDraft draft, int priority, ValueSource source) {
        this(draft, priority, BasicRenders.method(draft.renderKey()), source);
    }

    public SimpleRenderSlot(String key, String renderKey, int priority, ValueSource source, RenderCondition condition) {
        this(new SimpleSlotDraft(key, renderKey, condition), priority, source);
    }

    public SimpleRenderSlot(SlotDraft draft, int priority, RenderMethod method, ValueSource source) {
        this.draft = Objects.requireNonNull(draft, "draft");
        this.priority = priority;
        this.method = Objects.requireNonNull(method, "method");
        this.source = Objects.requireNonNull(source, "source");
        this.applied = new Revision(source.stamp().value());
    }

    @Override public String key() { return draft.key(); }
    @Override public String renderKey() { return draft.renderKey(); }
    @Override public RenderCondition condition() { return draft.condition(); }
    @Override public int priority() { return priority; }
    @Override public RenderMethod method() { return method; }
    @Override public ValueSource source() { return source; }
    @Override public Stamp applied() { return applied; }

    /** 同职责键的状态项连续绘制，同优先级按首次声明顺序排列。 */
    public static List<RenderSlot> ordered(List<? extends RenderSlot> slots) {
        var groups = new LinkedHashMap<String, List<RenderSlot>>();
        for (RenderSlot slot : slots) {
            var group = groups.computeIfAbsent(slot.key(), ignored -> new ArrayList<>());
            if (!group.isEmpty() && group.getFirst().priority() != slot.priority()) {
                throw new IllegalArgumentException("同职责键的绘制项必须使用相同优先级 " + slot.key());
            }
            group.add(slot);
        }
        var ordered = new ArrayList<>(groups.values());
        ordered.sort(Comparator.comparingInt(group -> group.getFirst().priority()));
        var result = new ArrayList<RenderSlot>(slots.size());
        for (var group : ordered) {
            group.sort(Comparator.comparingInt(slot -> slot.condition().order()));
            result.addAll(group);
        }
        return List.copyOf(result);
    }

    record Revision(long value) implements Stamp {
        @Override public boolean same(Stamp other) { return other != null && value == other.value(); }
    }
}
