package org.blackhuhu.commandsystem.api.database.data_base_client;

import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.preview.ControlPackPreview;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ControlPackCatalog;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.transfer.ControlPackTransfer;

/**
 * 一个逻辑客户端只持有一份 {@link DatabaseRegistry}，不按账号或界面复制实例。
 * {@link #get} 只能取得本地实例。COMMON 读取通过请求桩异步请求服务端，不阻塞渲染线程。
 * 请求桩只弱引用调用方的脏标记。收到有效的远端变更信号时，按订阅标识将本地标记置脏。
 * 切号或断连后清理旧账号的订阅和缓存，丢弃旧响应与旧通知，结束对应请求。
 * 账号的创建、切换和授权由服务端负责。
 *
 * <p>{@link ControlPackCatalog} 只展示当前连接收到的服务端目录。客户端不扫描控制包，
 * 不要求本机存在同名资源或自定义包。账号确认选包后，数据库为该代绑定提供
 * {@link ControlPackTransfer}。{@code controlPack:} 按需异步获取公开原文，文件网和展示烘焙在本端执行。
 * {@link ControlPackCatalog#openPreview} 另建限于目标包 preview/ 的 {@link ControlPackPreview}，
 * 不依赖正式选包。查询列表不打开预览。文件身份和订阅按授权范围隔离，同一授权内同版请求共享传输。
 * 缓存按服务器或存档、调用者、包键、正式或预览范围及相对路径隔离。
 * 命中缓存也须确认当前授权和版本，失去授权后禁止继续交付缓存或从磁盘副本回退。
 */
public interface ClientDatabaseRegistry extends DatabaseRegistry {
}
