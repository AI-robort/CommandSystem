package org.blackhuhu.commandsystem.api.sub_system.html.tree.update;

import org.blackhuhu.commandsystem.api.sub_system.html.css.CssEngine;
import org.blackhuhu.commandsystem.api.sub_system.html.css.CssRuleList;
import org.blackhuhu.commandsystem.api.sub_system.html.diff.Diff;
import org.blackhuhu.commandsystem.api.sub_system.html.diff.LoadRequest;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderRoot;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderTreeBuffer;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.util.Optional;

/**
 * 本页一次更新的工作区。读取文件网已经发布的输入和本批数据快照，由 {@link Diff#update}
 * 对照基准版本，将结构、CSS、事件、Lua 值快照、绘制方法引用及内容测量结果写入候选树。
 * 不在此帧读盘、操作画笔或调用只允许在游戏主线程访问的对象。
 *
 * <p>首次装载处理整页。增量更新只处理本批重载森林指定的目标，沿祖先恢复 CSS 和作用域上下文。
 * 变化通知进入下一批。失败时由协调方调用 {@link RenderTreeBuffer.Pending#fail}，
 * 已显示的树仍然可以绘制并接收输入。
 */
public interface HtmlUpdateFrame {
    /** 当前任务独占的候选缓冲，基准树通过 pending().base() 只读访问。 */
    RenderTreeBuffer.Pending pending();

    /** 在 beginUpdate 时固定的文件、来源与重载目标。 */
    LoadRequest request();

    /**
     * 与 request().root() 相同。兼容更新沿用逻辑身份与原 Ref。
     * 检查范围可以大于写入范围，只有实际改变的部分触发写时复制。
     */
    RenderRoot.Draft root();

    /**
     * 首次装载、结构、测量尺寸、布局声明或视口约束变化时为 true。
     * 仅绘制颜色等变化可复用原有几何。更新完成后才能据此决定是否排布。
     */
    boolean needsLayout();

    /**
     * 结束更新并交出候选树的独占写权限。需要排布时进入 LAYOUT，并返回本批整页排布帧，
     * 否则复用已发布几何，进入 READY_TO_PUBLISH 并返回空。两条路径均不能直接替换当前显示版本。
     * @throws IllegalStateException 同步未完成、重复交还或本批失效
     */
    Optional<HtmlLayoutFrame> complete();

    /** 现有 CSS 匹配引擎，不为 null；不修改其 API、匹配方法或规则。 */
    CssEngine cssEngine();

    /** 入口 Root 的可用屏幕区域，宽高非负。 */
    RenderArea bounds();

    /** 本批输入鼠标横坐标，与 bounds 使用同一缩放坐标系。 */
    int mouseX();

    /** 本批输入鼠标纵坐标。 */
    int mouseY();

    /** 本批动画更新使用的帧插值。 */
    float partialTick();

    /** 任一变化 CSS 表仍在栈上时为 true；内层弹栈不能清除外层变化。 */
    boolean cssChanged();

    /**
     * 为 owner 的第 index 个 CSS 来源压栈，固定本次规则与版本并比较独立消费检查点。
     * owner、来源对象与使用位置共同区分消费者；同来源用于不同 Root 时独立处理。
     * 来源列表增删或顺序变化时也必须使对应上下文失效，不能只检查剩余表的内容戳。
     * 返回的范围必须以后进先出的顺序关闭，异常也必须恢复引擎栈。
     */
    CssScope pushCss(RenderRoot owner, int index, CssRuleList rules);

    /** 一层 CSS 使用范围；不是共享规则表本身，也不是待消费脏项。 */
    interface CssScope extends AutoCloseable {

        /** 本次入栈实际采用的固定版本，只读、不为 null，不是可随来源变化的视图。 */
        Stamp version();

        /** 本使用位置的表是否变化；本次入栈后保持稳定。 */
        boolean changed();

        /**
         * 仅在该表完整作用范围内的 CSS 计算和声明装配全部成功后标记完成。
         * 包含生效上下文中的嵌套 Root 与不可见节点；不因完成一个节点就提前调用。
         */
        void complete();

        /**
         * 弹出本层并恢复引擎栈。只有已完成的范围可暂存本次 version，整页发布时才确认消费。
         * 异常退出的未完成范围不采纳，不推进共享规则的生产戳，也不盲吸出口的更晚版本。
         * 同步后其他页面或作用域的消费状态不受影响。
         */
        @Override
        void close();
    }
}
