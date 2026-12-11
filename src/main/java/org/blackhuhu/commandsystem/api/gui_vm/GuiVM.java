package org.blackhuhu.commandsystem.api.gui_vm;

import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.events.GuiEventListener;

/**
 * 一个客户端界面实例。按构建顺序由底向顶绘制，输入只交给最上方的激活层。
 * 该层未处理事件或在回调中关闭自己时，同一事件也不会继续投给下层。
 * 层的输入激活状态独立于可见性和控件焦点。
 */
public interface GuiVM extends Renderable, GuiEventListener, AutoCloseable {
    /** 本端存活期间唯一的编号，供各层定位本界面数据。不能单凭旧编号投递异步回调。 */
    int id();

    /** 使本实例的调用身份失效，清理所属层、订阅及界面数据。重复关闭无副作用。 */
    @Override
    void close();
}
