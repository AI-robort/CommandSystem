package org.blackhuhu.commandsystem.api.sub_system.html;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.gui_vm.RegisterRenderLayer;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.gui_vm.RenderLayer;
import org.blackhuhu.commandsystem.api.gui_vm.RenderLayerStore;
import org.blackhuhu.commandsystem.api.sub_system.html.file.CompiledFile;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderTreeBuffer;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.page.PageLua;

import java.util.Optional;

/**
 * 只属于一个 GuiVM 的 HTML 渲染层。创建、访问业务数据和发送指令始终沿用同一份
 * {@link RenderContext}。本层通过 {@link RenderLayerStore#read} 读取该界面的完整业务快照，
 * 同时登记 {@link #dataDirty()}。通知只安排更新，不修改正在绘制的树。
 * 每页独占一份双缓冲。只允许客户端宿主在帧间发布，首屏完成前显示加载进度，
 * 热更新时继续绘制旧树。关闭后到达的后台结果必须丢弃。
 *
 * <p>关闭和创建回滚须释放本页的监听、文件持有及临时 Ref，并通过
 * {@link RenderLayerStore#detach} 归还本页的数据。其他界面的同名层和共享模板不受影响。
 */
public interface HtmlPage extends RenderLayer {
    /**
     * HTML 渲染层的下属工厂。实现类用 {@link RegisterRenderLayer} 登记，
     * 层键为 {@link HtmlRegistry#KEY}，顺序来自工厂的注册声明。
     * 工厂从所属客户端的 GUI 注册表取得共享的 {@link HtmlRegistry}，不为每个页面另建注册表。
     */
    @FunctionalInterface
    interface Factory extends RenderLayer.Factory {
        /**
         * 通过渲染缓存装配时，必填字段 {@code data.page} 是 GUI 入口的 HTML 导入别名。
         * 用 {@link RenderContext.Configured#imported} 取得 GUI 后端准备的 {@link CompiledFile}。
         * 不在工厂中重新读取文件或持有文件网根。别名缺失、类型不符或
         * 直接传入文件路径时拒绝装配。本层业务初值取自 {@link RenderContext.Configured#initial()}。
         * 程序列表入口仍从创建快照的 {@code html.path} 和 {@code html.data} 取路径及业务初值。
         * 本层使用传入的 context 绑定客户端 html 存储，成功后交由页面负责释放。
         * 由同一 HTML 注册表取得页面专属的 {@link PageLua}，沿用本次上下文绑定页面。
         * 若构造中途失败，工厂须撤销尚未交付的绑定。
         */
        @Override HtmlPage create(RenderContext context, DataObject data);
    }

    /**
     * 将完整业务快照提交到本页已绑定的 {@link RenderLayerStore}，与指令写入共用同一条记录。
     * 多次提交后按最新完整快照更新。调用方不需要提供界面编号。
     * @throws IllegalStateException 当前页面已失效或数据绑定已解除
     */
    void submit(DataObject data);

    /** 本层业务快照的独立标记。更新开始时先置净，再向本层存储读取并登记。 */
    DirtyMarkTransfer dataDirty();

    /** 结构来源的独立标记。文件网订阅须在整组刷新并应用成功后由数据库确认版本。 */
    DirtyMarkTransfer structureDirty();

    /**
     * 固定一次读取所需的当前版本、进度与错误。绘制、输入命中和事件分发各自在一次操作中
     * 持有同一份视图，结束后归还。后台更新期间立即返回已有版本，不暴露候选树。
     * @throws IllegalStateException 页面已关闭
     */
    RenderTreeBuffer.View acquire();

    /** 只读取加载状态，不持有树。需要与画面对应时使用已取得视图中的进度。 */
    RenderTreeBuffer.Progress progress();

    /** 最近一次更新失败的原因。失败时保留上次可用页面，成功后清空。 */
    Optional<Throwable> lastError();
}
