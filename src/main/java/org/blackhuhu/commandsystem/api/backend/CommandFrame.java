package org.blackhuhu.commandsystem.api.backend;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;

import java.util.concurrent.CompletionStage;

/** 每次指令调用独立持有的上下文，不应保存在共享后端实例中。 */
public interface CommandFrame {
    /** 原始玩家或系统身份证。跨端执行时由本端按真实连接确认玩家。 */
    CallIdentity getIdentity();

    /** 异步调用子指令，继承身份。最大深度 32，同一根指令的所有分支和两端共享 1024 次。 */
    CompletionStage<DataObject> call(String input);
}
