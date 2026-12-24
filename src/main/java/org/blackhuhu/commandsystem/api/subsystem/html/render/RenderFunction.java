package org.blackhuhu.commandsystem.api.subsystem.html.render;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderFrame;

/**
 * CSS 和组件共同提供的单项渲染函数。更新帧为节点选定有序的函数列表。
 * 父节点分配宽度，子节点按该宽度报告最小高度。排布确定位置和最终高度后，
 * 绘制帧按已发布的列表依次绘制，任何一项都不消费渲染帧。
 *
 * <p>测量和绘制都只读传入的数据，使用同一版内容、字体及换行规则。
 * 共享函数不得保存节点或帧，后台测量下一版时仍可能在前台绘制当前版本。
 */
public interface RenderFunction {
    /**
     * 计算本项在给定宽度下需要的最小高度。例如文本按该宽度换行后报告所有行的总高度。
     * 可在后台排布时重复调用，不依赖画笔或上一次绘制结果。
     * 同一区域内重叠绘制的各项取最大需求，子节点的排列和间距由排布方法处理。
     *
     * @param data 当前节点已生效的渲染数据
     * @param width 分给本项的非负 GUI 宽度，零表示没有可用宽度。绘制宽度变化时重新测量
     * @return 本项需要的非负 GUI 高度，不受裁剪范围限制。仅填充已有区域的背景可返回 0
     */
    int minHeight(DataObject data, int width);

    /**
     * 在客户端渲染线程绘制本项。宿主已应用有效裁剪，函数须恢复自己更改的绘制状态。
     * 绘制期间不回写节点数据或重新排布。
     *
     * @param frame 本轮 GuiVM 传入的原始渲染帧
     * @param data 当前节点已发布的渲染数据
     * @param area 最终分配给本项的完整绘制区域，使用缩放后的 GUI 屏幕坐标，包含滚动偏移
     */
    void render(RenderFrame frame, DataObject data, RenderArea area);
}
