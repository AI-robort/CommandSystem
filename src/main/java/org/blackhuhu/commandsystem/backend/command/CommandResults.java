package org.blackhuhu.commandsystem.backend.command;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** 本端和跨端共用的可预期失败。成功时直接交付业务对象。 */
public final class CommandResults {
    private CommandResults() {}

    public static DataObject error(String code) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("errorCode", code));
    }

    public static CompletionStage<DataObject> reject(String code) {
        return CompletableFuture.completedFuture(error(code));
    }
}
