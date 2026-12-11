package org.blackhuhu.commandsystem.api.data_base_client;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;

import java.util.concurrent.CompletionStage;

/**
 * 客户端数据库。与服务端共用数据注册注解，本端仅装配本地读取方法和 COMMON 请求桩。
 * 本地读取方法通过所属模块的 {@link ModuleHandle#invoke} 调用。远程请求桩不持有服务端实例。
 * 账户的创建、切换和授权由服务端负责。监听能力由具体注册类另行提供。
 */
public interface ClientDatabaseRegistry extends Module {
    /**
     * 按数据获取键查询。本地读取可立即完成，COMMON 经请求桩异步取得服务端授权数据。
     * 不阻塞渲染线程。切号或断连后丢弃旧响应，并结束对应请求。
     *
     * @param key 本端可见的数据获取键
     * @param args 业务参数，无需填写账户信息
     * @return 数据快照。未知键、拒绝访问、请求过期或读取失败时异常完成
     */
    CompletionStage<DataObject> read(String key, DataObject args);
}
