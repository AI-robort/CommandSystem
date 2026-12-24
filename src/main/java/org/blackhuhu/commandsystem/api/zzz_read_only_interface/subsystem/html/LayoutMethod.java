package org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html;

import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterLayout;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderArea;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderValues;

import java.util.List;

/** {@link RegisterLayout} 登记的排布步骤。只操作本轮候选几何，不能修改已经发布的视图。 */
@FunctionalInterface
public interface LayoutMethod {
    /**
     * 按登记顺序执行。可能在后台更新时调用，不能访问画笔或保留排布对象。
     *
     * @param box 本节点在本次排布中的工作区域
     */
    void layout(Box box);

    /** 本次排布的工作区域。只在回调期间有效，读取的是更新阶段确定的生效参数。 */
    interface Box extends RenderValues {
        /** {@return 当前虚拟节点对应的文件节点} */
        FileNode getNode();

        /** {@return 父节点为当前实例提供的可用范围，根节点使用页面范围} */
        RenderArea getAvailableArea();

        /** {@return 此前步骤确定的区域，与可用范围均相对父内容区} */
        RenderArea getArea();

        /**
         * 提交本步骤的区域，后续步骤能看到该结果。
         *
         * @param area 相对父内容区的候选区域
         * @throws IllegalArgumentException 宽或高为负
         */
        void setArea(RenderArea area);

        /** {@return 按展开顺序排列的子项} 列表结构只读，排布期间可调整子项的位置和尺寸。 */
        List<Box> children();
    }
}
