package org.blackhuhu.commandsystem.api.gui_vm.input;

/**
 * GuiVM 将输入帧投递给目标行为或渲染层的默认处理方法。
 * 目标可使用 {@link GuiAction} 声明实例方法，也可直接返回此接口的实现。
 */
@FunctionalInterface
public interface GuiActionHandler {
    /**
     * 在客户端主线程决定是否消费。持续行为首次接手 BEGIN 后，继续收到同一操作的
     * UPDATE 和唯一的 END 或 CANCEL。默认处理只接收当前帧。
     *
     * @param frame 本次投递的只读快照
     * @return 首次投递返回 true 表示消费，false 表示交回 GuiVM 继续分派。捕获期间的后续返回值由 GuiVM 忽略。
     */
    boolean handle(GuiInputFrame frame);
}
