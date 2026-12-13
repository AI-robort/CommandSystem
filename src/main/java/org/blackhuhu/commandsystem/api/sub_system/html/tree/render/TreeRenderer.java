package org.blackhuhu.commandsystem.api.sub_system.html.tree.render;

/**
 * 每次 HTML 层绘制只消费 {@link RenderFrame#view()} 固定的版本。
 * 首次加载没有当前树时绘制加载进度或首次加载错误。已有当前树时，即使后台正在更新、
 * 排布或上次构建失败，也继续显示这个完整版本。
 *
 * <p>先画本作用域的全部节点，再按 rootList 深度优先绘制子作用域，命中顺序相反。
 * RenderStack 只换算相对位置、滚动偏移和裁剪区域。
 * 按节点槽位顺序调用 {@link RenderFrame#draw(RenderSlot, java.util.Set, org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea)}。
 * 条件未满足时跳过该项。命中时使用槽内的共享方法引用及本版值快照。
 *
 * <p>绘制不查注册表、不读取候选树、不匹配 CSS、不重新测量、不启动 Lua 或后台任务。
 * 异常时恢复画笔、坐标和裁剪状态并传播错误，页面宿主在 finally 中归还视图。
 */
@FunctionalInterface
public interface TreeRenderer {
    /** 入口与进度均取自 frame，不另传可能来自其他版本的 Root。 */
    void render(RenderFrame frame);
}
