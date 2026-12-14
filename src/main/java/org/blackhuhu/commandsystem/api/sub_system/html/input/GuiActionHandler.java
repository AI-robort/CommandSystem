package org.blackhuhu.commandsystem.api.sub_system.html.input;

/**
 * 节点投递按键帧时调用的函数。组件的 {@link GuiAction} 方法在节点装配时绑定到该节点的实例。
 * 节点也可用相同签名处理自己的操作，或把帧适配到已装配的 HTML 事件。
 */
@FunctionalInterface
public interface GuiActionHandler {
    /**
     * 在客户端主线程依据已发布节点决定是否消费。HTML 事件经页面入口提交给本端 Lua 调度器，
     * 不等待脚本返回。首次接手 BEGIN 后，该函数继续收到同一操作的
     * UPDATE 和唯一的 END 或 CANCEL。节点在终态投递完成后释放捕获。
     *
     * @param frame 本次投递的只读快照
     * @return 首次投递返回 true 表示消费，false 表示交回节点继续分派。捕获期间的后续返回值由节点忽略。
     */
    boolean handle(GuiInputFrame frame);
}
