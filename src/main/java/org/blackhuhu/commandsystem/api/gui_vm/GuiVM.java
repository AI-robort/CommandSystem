package org.blackhuhu.commandsystem.api.gui_vm;

import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.events.GuiEventListener;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.gui_vm.config.GuiConfig;
import org.blackhuhu.commandsystem.api.gui_vm.config.GuiSource;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiInputFrame;

import java.util.Optional;
import java.util.concurrent.CompletionStage;

/**
 * 一个客户端界面实例。每个实例按层键管理自己装入的层，同名层在不同实例之间相互独立。
 * 各层通过共享的 {@link RenderContext#execute(String)} 向本界面内的其他层发送指令。
 * 创建时按注册的 order 升序排列，同序号保持传入列表的顺序。按构建顺序由底向顶绘制，
 * 输入只交给最上方的激活层。
 * 该层未处理事件或在回调中关闭自己时，同一事件也不会继续投给下层。
 * 层的输入激活状态独立于可见性和控件焦点。
 */
public interface GuiVM extends Renderable, GuiEventListener, AutoCloseable {
    /**
     * {@link GuiRegistry.Configured} 打开的文件界面。首次装配及热更新均在帧间整体发布，
     * 同一次渲染或输入分发只能看到同一版层顺序、命中关系和按键表。热更新保持界面实例和 id。
     *
     * <p>订阅的是作用域内的入口键。build.json 修改该键时，保留旧画面与本次业务初值，
     * 在新路径的静态依赖和候选层准备成功后再一起切换。层参数相同但 import 目标变化时
     * 也须更新受影响的层。普通依赖内容更新继续由原层增量处理。
     * 失去原绑定或授权时直接关闭，不能保留旧账号的画面或改投其他来源。
     *
     * <p>仅改按键时复用已有层。层增删、顺序调整或配置变化时复用未变的层，
     * 准备完成后再切换。替换输入目标或按键表前向原目标发出 CANCEL，清理待确认的手势。
     * 失败时只回收本轮新建的资源，旧版继续绘制和接收输入。迟到的结果不能覆盖更新的版本。
     */
    interface Configured extends GuiVM, GuiSource.Keyed {
        /**
         * 首版配置、按键和所需层全部就绪并发布时完成。无需等待 Screen 的首次绘制。
         * 初次装配失败时异常完成并清理未交付资源，提前关闭时取消等待。
         * 热更新不替换或重复完成此阶段，宿主不能在游戏线程阻塞等待。
         */
        CompletionStage<Void> ready();

        /** 最近一次成功发布的配置快照。首次发布前及关闭后为空。 */
        Optional<GuiConfig> configuration();

        /** 最近一次装配失败的原因，包含入口和出错字段或层键。下一次成功发布后清除。 */
        Optional<Throwable> lastError();

        /** 停止接收输入和发布，取消待处理工作，归还配置根、层及监听。重复关闭无副作用。 */
        @Override void close();
    }

    /**
     * GUI 入口文件或程序创建快照中可选的按键表字段，值为有序 {@link DataObject}。
     * 字段名是完整行为键，每项为一组物理键与状态。省略或传空表时使用默认输入帧。
     * 每个 GuiVM 独立记录按下集合、进行中的操作和当前输入层，共享配置不共享输入状态。
     * 统一打包成 {@link GuiInputFrame} 交给最上方激活层。GuiVM 根据命中目标支持的行为决定手势和投递阶段。
     * 换层、失焦或关闭时先取消旧层的操作，旧按键的松开不能在新层触发行为。
     */
    String KEYBINDINGS = "keybindings";

    /**
     * 在本客户端所有存活的界面中唯一，与各层的 {@link RenderContext#guiVmId()} 一致。
     * 各层在各自的 {@link RenderLayerStore} 中使用这个实例键，指令调用方无需传入。
     */
    int id();

    /** 先使上下文失效，再在客户端渲染线程按构造逆序释放所属层、订阅和各层的本实例数据。重复关闭无副作用。 */
    @Override
    void close();
}
