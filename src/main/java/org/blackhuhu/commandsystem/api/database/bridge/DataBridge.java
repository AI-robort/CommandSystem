package org.blackhuhu.commandsystem.api.database.bridge;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

import java.util.concurrent.CompletionStage;

/** 一次读取或更新操作，可直接绑定数据保存实例的方法，例如 {@code storage::read}。 */
@FunctionalInterface
public interface DataBridge {
    /**
     * 发起调用并立即返回。业务失败时返回带错误码的 {@link DataObject}，意外异常使异步结果异常完成。
     *
     * @param data 本次调用的参数。支持无参调用的桥以 {@code null} 表示无参。
     * @return 本次调用的异步结果，返回时可能已完成
     */
    CompletionStage<DataObject> call(DataObject data);
}
