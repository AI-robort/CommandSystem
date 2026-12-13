package org.blackhuhu.commandsystem.api.sub_system.html.tree.box;

/**
 * 渲染区域：不可变的矩形快照。
 *
 * <p>同一类型同时承担三种语义，由持有者决定坐标含义：
 * <ul>
 *   <li>{@link RenderBox#frame()}：本节点全部渲染项的绘制区（border box），
 *       坐标位于父盒的画布坐标系；根盒使用屏幕坐标系；</li>
 *   <li>{@link ChildBoxes#window()}：子级的可视窗口（content box），
 *       与 frame 同一坐标系，且必须包含于 frame；</li>
 *   <li>{@link ChildBoxes#canvas()}：x、y 是画布原点相对 window 左上角的偏移
 *       （小于窗口的轴取居中偏移，超出窗口的轴滚动取负），w、h 是子内容总尺寸，
 *       用于确定居中位置与限制滚动范围。</li>
 * </ul>
 *
 * <p>宽、高不得为负数；尚未排布时由调用方以 null 表示（canvas 除外，用全 0 表示
 * 尚未排布）。本类型不触发布局、绘制或数据更新。包成 record 的目的：
 * 以后扩展加字段（如滚动偏移）不动签名。
 */
public record RenderArea(int x, int y, int w, int h) {
}
