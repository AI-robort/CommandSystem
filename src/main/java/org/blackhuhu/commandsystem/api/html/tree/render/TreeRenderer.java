package org.blackhuhu.commandsystem.api.html.tree.render;

import org.blackhuhu.commandsystem.api.html.tree.RenderRoot;

/**
 * 绘制已就绪的页面。宿主在调用期间持有整页读锁，确保根、后代和绘制来源属于同一批次。
 * 先画当前作用域的全部节点，再按挂载顺序深度优先进入子作用域。
 * 绘制只消费布局快照，不消费通知、更新数据或重写几何。
 */
@FunctionalInterface
public interface TreeRenderer {
    /** 入口须使用空坐标栈，返回时恢复入口裁剪区。 */
    void render(RenderRoot root, RenderFrame frame);
}
