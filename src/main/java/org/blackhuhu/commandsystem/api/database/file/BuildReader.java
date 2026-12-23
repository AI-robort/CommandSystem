package org.blackhuhu.commandsystem.api.database.file;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

import java.util.concurrent.CompletionStage;

/** 存储通过 DataStorage.BUILD_READER 取得本端入口。只用于模块自己的静态配置和烘焙。 */
public interface BuildReader {
    /** 固定资源 commandsystem:defaults/build.json 中本端 client 或 server 段的副本。 */
    DataObject manifest();

    /**
     * 以本端系统身份把清单引用“句柄键:文件路径”交给已注册句柄，返回 read 操作的结果。
     * 请求对象只含 request 字段。错误引用返回 INVALID_REFERENCE，签发与读取错误保留原错误码。
     * 不得将玩家输入作为系统调用的引用，也不能把本入口交给玩家。
     */
    CompletionStage<DataObject> read(String reference);
}
