package org.blackhuhu.commandsystem.subsystem.backend.command;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry.Code;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;

/** 统一构造本端指令回执。详细故障只写入本端日志。 */
final class CommandResults {
    private static final Logger LOGGER = LoggerFactory.getLogger(CommandResults.class);
    private final DataObjectCodec objects;

    CommandResults(DataObjectCodec objects) {
        this.objects = objects;
    }

    DataObject success(DataObject data) {
        return objects.builder().put("code", Code.SUCCESS.name()).put("message", "").put("data", data).build();
    }

    CompletableFuture<DataObject> reject(Code code) {
        return CompletableFuture.completedFuture(error(code));
    }

    DataObject failure(Code code, String context, Throwable cause) {
        LOGGER.error("指令调用失败 [{}] {}", code, context, cause);
        return error(code);
    }

    private DataObject error(Code code) {
        String message = switch (code) {
            case SYNTAX -> "指令语法错误";
            case UNKNOWN_COMMAND -> "未知指令";
            case COMMAND_DISABLED -> "指令已失效";
            case INVALID_ARGUMENT -> "指令参数无效";
            case FORBIDDEN -> "无权调用该指令";
            case UNAVAILABLE -> "指令系统暂时不可用";
            case EXECUTION_FAILED -> "指令执行失败";
            case INTERNAL -> "指令系统内部错误";
            case SUCCESS -> throw new IllegalArgumentException("成功回执需要业务数据");
        };
        return objects.builder().put("code", code.name()).put("message", message).putNull("data").build();
    }

    /** 只有转发方法返回完整回执。本地业务字段即使恰好同名，也始终放在 data 内。 */
    static DataObject forwarded(DataObject reply) {
        Code code = Code.valueOf(reply.getString("code"));
        String message = reply.getString("message");
        if (reply.values().size() != 3) throw new IllegalArgumentException("转发回执字段无效");
        var data = reply.get("data").orElseThrow();
        if (code == Code.SUCCESS) {
            if (!message.isEmpty()) throw new IllegalArgumentException("成功回执的消息应为空");
            if (!DataTypes.OBJECT.equals(data.type())) throw new IllegalArgumentException("成功回执缺少业务快照");
        } else if (!data.isNull()) {
            throw new IllegalArgumentException("失败回执不能携带业务数据");
        }
        return reply;
    }
}
