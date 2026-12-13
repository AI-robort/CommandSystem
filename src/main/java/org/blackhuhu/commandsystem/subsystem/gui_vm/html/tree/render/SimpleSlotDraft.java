package org.blackhuhu.commandsystem.subsystem.gui_vm.html.tree.render;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.RenderCondition;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.SlotDraft;

import java.util.Objects;

/** 可跨节点共享的绘制声明，仅在更新时绑定实例数据。 */
public record SimpleSlotDraft(String key, String renderKey, RenderCondition condition) implements SlotDraft {
    public SimpleSlotDraft {
        validateKey(key);
        validateKey(renderKey);
        Objects.requireNonNull(condition, "condition");
    }

    public SimpleSlotDraft(String key, String renderKey) { this(key, renderKey, RenderCondition.ALWAYS); }

    static void validateKey(String key) {
        if (Objects.requireNonNull(key, "key").isBlank()) throw new IllegalArgumentException("绘制键不能为空");
    }
}
