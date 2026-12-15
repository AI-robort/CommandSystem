package org.blackhuhu.commandsystem.api.database.command;

import org.blackhuhu.commandsystem.api.backend.command.CommandFrame;
import org.blackhuhu.commandsystem.api.database.bridge.DataHandle;
import org.blackhuhu.commandsystem.api.database.bridge.RegisterDataHandle;

/**
 * 当前帧的数据库入口。业务调用 {@link #open} 只传签发键和请求。
 * 宿主从当前逻辑调用栈取出 {@link CommandFrame}，将该帧和隔离后的请求交给
 * {@link RegisterDataHandle} 方法。当前帧的来源随调用传递，不依赖线程身份或业务字段。
 *
 * <p>父帧暂停时不得使用父帧的入口。子调用继承原来源，经自己的帧取得访问权。
 * 每次桥调用使用当前活动帧的暂存视图。串行子帧能看到父帧已合并的结果，
 * 并行子帧从相同的父视图开始。只有成功的根帧才能发布业务变更和监听通知。
 */
public interface CommandDataFrame extends DataHandle.Access {
    /**
     * 仅在宿主正在执行当前签发方法时取得一次性构建器。宿主绑定当前入口、原来源和存储，
     * 按桥保留经过筛选的范围。普通指令不能自行构造获准访问的句柄。
     *
     * @throws IllegalStateException 未处于签发过程、帧不在栈顶或已经失效
     */
    DataHandle.Builder handle();
}
