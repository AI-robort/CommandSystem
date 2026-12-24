package org.blackhuhu.commandsystem.api.gui_vm;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.LuaFunction;

import java.util.Optional;

/**
 * 同一个 {@link GuiVM} 内各渲染层按消息键收发数据的邮箱帧。每个界面的邮箱相互独立。
 *
 * <p>消息从发送层之后开始传递。上方的层在本轮绘制时即可接收，
 * 下方的层在下一轮绘制时可以接收。再次轮到发送层之前，GuiVM 丢弃该层上轮发出且仍未消费的消息。
 */
public interface MailFrame {
    /**
     * 取得绑定当前界面和发送层的只写函数，可作为 {@code mail.send} 放入 Lua 私有函数表。
     * 脚本依次传入消息键和消息数据表。函数可在渲染回调之外异步调用，消息由渲染线程投递。
     * 入队成功时返回空的 Lua 返回值列表。参数无效或来源已失效时，调用异常完成。
     */
    LuaFunction getSender();

    /** 以当前渲染层的身份发送消息。同一消息键下的多条消息按发送顺序排列。 */
    void send(String key, DataObject data);

    /** 查看该键下本层可接收的第一条消息，保留消息供后续读取。没有消息时返回空。 */
    Optional<DataObject> peek(String key);

    /** 取出并消费该键下本层可接收的第一条消息，后续层无法再取得该条消息。没有消息时返回空。 */
    Optional<DataObject> take(String key);
}
