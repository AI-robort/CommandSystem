package org.blackhuhu.commandsystem.api.html.tree;

/** 一个节点可同时激活多个状态。顺序号大的状态画在上层，DEFAULT 仅表示未限定状态。 */
public enum NodeState {
    DEFAULT(0), HOVER(1), FOCUS(2), ACTIVE(3), CHECKED(4), DISABLED(5);

    private final int order;

    NodeState(int order) { this.order = order; }

    public int order() { return order; }
}
