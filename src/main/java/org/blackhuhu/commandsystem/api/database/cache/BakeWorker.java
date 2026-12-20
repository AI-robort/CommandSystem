package org.blackhuhu.commandsystem.api.database.cache;

import java.util.Optional;
import java.util.concurrent.CompletionStage;

/** 每端独立的后台烘焙队列。 */
public interface BakeWorker extends AutoCloseable {
    /** 返回一个尚未完成的任务名，空闲时为空。 */
    Optional<String> current();

    /** 写出当前仍然有效的待写快照。 */
    CompletionStage<Void> flush();

    @Override void close();
}
