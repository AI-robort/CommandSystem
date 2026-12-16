package org.blackhuhu.commandsystem.api.gui_vm;

import net.minecraft.client.gui.components.Renderable;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.gui_vm.config.GuiConfig;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputFrame;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputRouter;

import java.util.concurrent.CompletionStage;

/** GuiVM 内的一层屏幕渲染实例。每次创建界面时独立构造，状态仅属于当前界面。 */
public interface RenderLayer extends Renderable, AutoCloseable {
    /** 只读命中查询。不会产生输入帧或改变焦点。 */
    boolean isMouseOver(double x, double y);

    /**
     * 唯一输入入口。GuiVM 在客户端主线程交付已打包的帧，空绑定表也走本入口。
     * 层在本次视图有效期内通过 {@link GuiInputRouter#dispatch} 提供命中链、焦点链及默认处理方法。
     * 支持的行为由命中目标声明，手势识别、延迟确认和操作编号归 GuiVM 所有。
     * 失焦、换层或关闭时原层收到 CANCEL 并清理本地状态。没有可用视图时可直接返回 false。
     *
     * @return 已消费或正在等待手势确认时为 true。false 交还宿主，同一次输入不投给下层
     */
    boolean onInput(GuiInputFrame frame, GuiInputRouter router);

    /** 是否参与本次界面的输入目标选择。 */
    boolean isActive();

    /** 启用或停用本层的输入，不改变绘制顺序。 */
    void setActive(boolean active);

    /** 释放本层的订阅并归还所属界面的 {@link RenderLayerStore} 记录。重复关闭无副作用。 */
    @Override
    void close();

    /**
     * 装配时还需要异步准备依赖的层可提供此扩展。普通层在工厂成功返回后即可发布。
     * GuiVM 等待所有新增或替换层就绪，期间保留上一版。任一失败时逆序关闭整批候选层。
     */
    interface Preparing extends RenderLayer {
        /**
         * 本层具备发布条件时完成。准备必须能在未参与绘制、未取得输入焦点时完成。
         * 初始资源无效时异常完成，关闭或过期后不得用迟到的结果恢复本层。
         */
        CompletionStage<Void> ready();
    }

    /**
     * 由 {@link RegisterRenderLayer} 标注的可复用工厂。注册表只缓存工厂，
     * 每次调用都须创建独立的层，不得在共享字段中保存当前界面的状态。
     */
    @FunctionalInterface
    interface Factory {
        /**
         * 由界面注册表在客户端渲染线程调用。成功返回后由界面接管该层，
         * 有业务数据的层按自己的层键从客户端数据库取得 {@link RenderLayerStore}，
         * 使用本次 context 绑定该层的初始快照。若创建途中抛出异常，工厂负责清理尚未交付的资源及绑定。
         *
         * @param context 所属界面各层共用的上下文。层通过它发出指令，工厂不得跨界面缓存
         * @param data 文件装配时仅为对应 {@link GuiConfig.Layer#data()}，不含其他层、按键表或宿主初值。
         *             此时 context 为 {@link RenderContext.Configured}，工厂只能按别名取得已导入的依赖。
         *             程序列表入口保留原有的整份创建快照
         * @return 仅供该 GuiVM 使用的非空新渲染层
         */
        RenderLayer create(RenderContext context, DataObject data);
    }
}
