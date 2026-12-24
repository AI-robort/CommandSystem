package org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html;

import org.blackhuhu.commandsystem.api.gui_vm.OperationFrame;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterComponent;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderFunction;
import org.blackhuhu.commandsystem.api.subsystem.html.render.VirtualNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

import java.util.List;

/**
 * {@link RegisterComponent} 登记的共享组件工厂。注册时只保存声明。
 * 虚拟节点首次需要组件时才创建实例，同一页面的不同循环项也各有自己的实例。
 * 工厂不得保存某个页面的节点、交互状态或组件实例。
 */
@FunctionalInterface
public interface HtmlComponent {
    /**
     * 为当前虚拟节点创建组件。兼容更新和按稳定键重排时沿用原实例。
     * 创建失败时放弃本次绑定，不能发布部分结果。
     *
     * @param node 该虚拟节点直接关联的文件节点
     * @param bindings 本次创建期间的默认样式和排布声明入口，返回后不得保留
     * @return 仅属于本节点的新实例
     */
    Instance create(FileNode node, Bindings bindings);

    /** 组件可以提供默认外观。相同属性由 CSS 或标签覆盖时，只为最终生效值生成绘制项。 */
    interface Bindings {
        /**
         * 声明可替换的默认样式，例如按钮的背景颜色。
         *
         * @param key 已登记的 CSS 属性键
         * @param value 交给对应属性方法的默认值
         */
        void style(String key, String value);

        /**
         * 添加排布方法。
         *
         * @param key 排布方法键，例如文本测量使用的 {@code measure-text}
         */
        void layout(String key);
    }

    /**
     * 虚拟节点持有的组件。需要释放资源的实例可实现 {@link AutoCloseable}，
     * 由页面在节点移除或页面关闭且旧视图不再使用该实例时释放。
     */
    interface Instance {
        /**
         * 更新帧取得组件固有的渲染函数，例如输入框的文字和光标。
         * 这些项按返回顺序保留，CSS 和标签不能替换。可替换的外观通过 {@link Bindings#style} 提供。
         * 更新时可以交付新列表，不能改动旧视图正在使用的列表。普通绘制帧复用已发布的结果。
         *
         * @return 有序的只读函数列表，无固有绘制时返回空列表
         */
        List<RenderFunction> render();

        /**
         * 标签指定的方法和系统方法都未消费操作时，才交给组件处理。
         * 可通过 {@link DataObject#put(String, Object)} 更新节点数据，不得等待脚本结果。
         *
         * @param frame 本次操作原帧，按 {@link OperationFrame#getKey()} 选择处理方式
         * @param node 当前目标的操作视图，仅在本次回调期间有效
         * @return true 表示已消费并终止传递，false 允许继续向父节点传递
         */
        boolean operate(OperationFrame frame, OperationNode node);
    }

    /**
     * 操作期间可写的虚拟节点。区域和命中依据沿用当前画面，
     * 字段写入只影响本节点待发布的数据。实际变化的字段触发更新，
     * 不修改当前绘制快照、共享模板或其他节点。
     */
    interface OperationNode extends VirtualNode {}
}
