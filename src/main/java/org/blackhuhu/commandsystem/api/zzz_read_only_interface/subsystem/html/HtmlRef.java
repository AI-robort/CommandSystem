package org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html;

import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;
import org.blackhuhu.commandsystem.api.subsystem.html.HtmlRegistry;
import org.blackhuhu.commandsystem.api.subsystem.html.render.VirtualNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.gui_vm.RenderLayer;

import java.util.List;
import java.util.Optional;

/**
 * 一个 GuiVM 中的 HTML 页面实例。页面共享编译后的模板和无状态方法，
 * 各自持有节点实例、交互状态、排布结果和页面脚本。由 GuiVM 驱动邮箱、绘制和操作。
 *
 * <p>客户端渲染线程在帧间一起发布节点树、绘制顺序和命中范围。
 * 加载期间继续使用最近一次成功的视图，失败或已过期的更新不能替换它。
 */
public interface HtmlRef extends RenderLayer, AutoCloseable {
    /** 通过现有渲染层工厂注册入口登记，层键为 {@link HtmlRegistry#KEY}。 */
    @FunctionalInterface
    interface Factory extends RenderLayer.Factory {
        /** 每次成功创建都返回独立页面。失败时由工厂释放尚未交付的资源。 */
        @Override HtmlRef create(GuiVM guiVM, DataObject data);
    }

    /**
     * 替换本页的外部参数。可以跨线程提交，连续提交可以只应用最新一份。
     *
     * @param data 提交时取得整份字段快照，不覆盖 Lua 私有值
     * @throws IllegalStateException 页面已经关闭
     */
    void submit(DataObject data);

    /** {@return 当前已发布的只读视图，首次发布前及关闭后为空} 读取不等待后台更新。 */
    Optional<View> getView();

    /** {@return 最近一次加载或更新失败的原因，下一次成功发布后为空} */
    Optional<Throwable> getLastError();

    /** {@return 页面是否已关闭} 关闭后不再接受更新，迟到的结果直接丢弃。 */
    boolean isClosed();

    /** 由所属 GuiVM 在渲染线程释放本页的监听、组件和脚本绑定。重复关闭无副作用。 */
    @Override void close();

    /**
     * 一次发布的完整快照。集合均只读，后续发布不会改变已取得的节点或几何。
     * 读取同一次操作所需的数据时应复用同一个视图。
     */
    interface View {
        /**
         * {@return 按文档顺序排列的顶层虚拟节点，列表只读}
         * 通过 {@link VirtualNode#children()} 遍历展开结果，
         * 每个节点的生效函数由 {@link VirtualNode#getRenderMethods()} 给出。
         */
        List<VirtualNode> getRoots();

        /**
         * 按当前视图的绘制层级与裁剪范围命中。同一节点的多个渲染函数共用一个命中目标。
         *
         * @param x GUI 屏幕横坐标
         * @param y GUI 屏幕纵坐标
         * @return 当前节点树中最上方可命中的虚拟节点本身，空白位置返回空
         */
        Optional<VirtualNode> hitTest(int x, int y);
    }
}
