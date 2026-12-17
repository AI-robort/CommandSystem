package org.blackhuhu.commandsystem.api.gui_vm;

import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.events.GuiEventListener;

/**
 * 一个客户端界面实例。各层按注册的 order 升序绘制，同序号保持创建时的传入顺序。
 * 同一界面的各层共用 {@link RenderContext}，不同界面的层实例相互独立。
 *
 * <p>保留 {@link GuiEventListener} 以便宿主直接接入。界面不取得焦点，不处理或消费
 * 键盘、字符和鼠标事件，也不向渲染层分发输入。绘制时仍传递当前鼠标坐标。
 */
public interface GuiVM extends Renderable, GuiEventListener, AutoCloseable {
    /** 在本客户端所有存活的界面中唯一，与 {@link RenderContext#guiVmId()} 一致。 */
    int id();

    /** 先使上下文失效，再在客户端渲染线程按构造逆序释放各层。重复关闭无副作用。 */
    @Override
    void close();
}
