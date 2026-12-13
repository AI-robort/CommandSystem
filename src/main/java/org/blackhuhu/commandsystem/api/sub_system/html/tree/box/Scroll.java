package org.blackhuhu.commandsystem.api.sub_system.html.tree.box;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.ValueSource;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.event.EventMethod;

/** 一个容器的滚动输入、拖动身份及已发布的滚动条几何。 */
public interface Scroll extends EventMethod {
    /** 候选树中可滚动的容器。只改变候选画布位置，当前显示版本保持不动。 */
    interface Target extends ChildBoxes {
        Scroll scrolling();
        void scrollCanvas(RenderArea canvas);
    }

    /** 单轴轨道和滑块的几何快照。 */
    record Axis(RenderArea track, RenderArea thumb) {}

    /** 每个节点单独保存滚动条几何，交给共享绘制方法。未显示的轴返回 null。 */
    interface Decoration extends ValueSource.Snapshot {
        Axis horizontal();
        Axis vertical();
    }

    Decoration decoration();
    int depth();
    boolean horizontal();
    boolean vertical();
    Object dragToken(boolean horizontal);
    boolean drag(boolean horizontal, double thumbStart);
}
