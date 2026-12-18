package org.blackhuhu.commandsystem.backend.command;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry.Code;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromMap;

/** 统一构造本端指令回执。详细故障只写入本端日志。 */
final class CommandResults {
    private static final Logger LOGGER = LoggerFactory.getLogger(CommandResults.class);
    private final DataCodecRegistry objects;

    CommandResults(DataCodecRegistry objects) {
        this.objects = objects;
    }

    DataObject success(DataObject data) {
        return receipt(Code.SUCCESS, "", Objects.requireNonNull(data));
    }

    private DataObject receipt(Code code, String message, DataObject data) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("code", code.name());
        fields.put("message", message);
        fields.put("data", data);
        return fromMap(objects, fields);
    }

    CompletableFuture<DataObject> reject(Code code) {
        return CompletableFuture.completedFuture(error(code));
    }

    DataObject failure(Code code, String context, Throwable cause) {
        LOGGER.error("指令调用失败 [{}] {}", code, context, cause);
        return error(code);
    }

    static String message(Code code) {
        return switch (code) {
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
    }

    DataObject error(Code code) {
        return receipt(code, message(code), null);
    }

    DataObject error(Code code, String description) {
        return receipt(code, description.isEmpty() ? message(code) : description, null);
    }

    /** 只有转发方法返回完整回执。本地业务字段即使恰好同名，也始终放在 data 内。 */
    DataObject forwarded(DataObject reply) {
        if (!(reply instanceof org.blackhuhu.commandsystem.util.data_object.DataObject))
            throw new IllegalArgumentException("转发回执需要受管的数据对象");
        Code code = Code.valueOf(reply.get("code").orElseThrow().toJava(String.class));
        String message = reply.get("message").orElseThrow().toJava(String.class);
        if (reply.values().size() != 3) throw new IllegalArgumentException("转发回执字段无效");
        var data = reply.get("data").orElseThrow().current();
        if (data.type() == null)
            throw new IllegalArgumentException("回执缺少数据字段");
        if (code == Code.SUCCESS) {
            if (!message.isEmpty()) throw new IllegalArgumentException("成功回执的消息应为空");
            if (!DataTypes.OBJECT.equals(data.type())) throw new IllegalArgumentException("成功回执缺少业务快照");
        } else if (!data.isNull()) {
            throw new IllegalArgumentException("失败回执不能携带业务数据");
        }
        return reply;
    }
}
