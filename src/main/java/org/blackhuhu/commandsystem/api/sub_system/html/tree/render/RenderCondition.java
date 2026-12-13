package org.blackhuhu.commandsystem.api.sub_system.html.tree.render;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.NodeState;

import java.util.Objects;
import java.util.Set;

/**
 * 绘制项的不可变激活条件：所列状态必须全部激活，空集表示无状态限定。
 * 条件可共享，当前状态只能存于 Node；本类型不保存当前节点或绘制结果。
 */
public record RenderCondition(Set<NodeState> requiredStates) {

    public static final RenderCondition ALWAYS = new RenderCondition(Set.of());

    public RenderCondition {
        requiredStates = Set.copyOf(requiredStates);
        if (requiredStates.contains(NodeState.DEFAULT)) {
            throw new IllegalArgumentException("DEFAULT 不是激活状态，无状态限定请使用空集");
        }
    }

    /** 只读判定，不取业务值、不生成激活项列表，也不推进任何版本。 */
    public boolean matches(Set<NodeState> states) {
        return Objects.requireNonNull(states, "states").containsAll(requiredStates);
    }

    /** 同职责键内的状态层序；无条件项为 0，组合条件采用所需状态的最大层序。 */
    public int order() {
        int order = 0;
        for (NodeState state : requiredStates) {
            order = Math.max(order, state.order());
        }
        return order;
    }
}
