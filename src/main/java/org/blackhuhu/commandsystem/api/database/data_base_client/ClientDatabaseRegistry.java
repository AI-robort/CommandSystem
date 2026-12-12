package org.blackhuhu.commandsystem.api.database.data_base_client;

import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;

/**
 * 一个逻辑客户端只持有一份 {@link DatabaseRegistry}，不按账号或界面复制实例。
 * {@link #get} 只能取得本地实例。COMMON 读取通过请求桩异步请求服务端，不阻塞渲染线程。
 * 请求桩只弱引用调用方的脏标记。收到有效的远端变更信号时，按订阅标识将本地标记置脏。
 * 切号或断连后清理旧账号的订阅和缓存，丢弃旧响应与旧通知，结束对应请求。
 * 账号的创建、切换和授权由服务端负责。
 *
 * <p>账号管理随绑定接收服务端确认的可选控制包键。绑定内换包按独立的选包版本判新，
 * 不依赖账号快照的随机修订标识，也不要求切号。只接收当前绑定的更新，忽略晚到的旧版本。
 * 切号、取消选择或断连时使旧选择及相应读取失效。业务方通过本地
 * {@link org.blackhuhu.commandsystem.api.database.control_pack.ControlPackData} 读取，
 * 无需取得、传递或回送包键。客户端缺少对应包时不得回退到先前的包。
 */
public interface ClientDatabaseRegistry extends DatabaseRegistry {
}
