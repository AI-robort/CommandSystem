package org.blackhuhu.commandsystem.api.gui_vm;

import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.events.GuiEventListener;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiKeyInput;
import org.blackhuhu.commandsystem.api.gui_vm.input.GuiKeyTarget;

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
     * 创建快照中可选的按键表字段，值为从数据库取得的有序 {@link DataObject}。
     * 字段名是完整行为键，每项为一组物理键与状态。省略或传空表时保持原有输入。
     * 每个 GuiVM 独立记录按下集合、进行中的操作和当前输入层，共享配置不共享输入状态。
     * 先选最上方激活层，再向支持 {@link GuiKeyTarget} 的目标交付 {@link GuiKeyInput}。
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
