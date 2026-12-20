package org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend;


import org.blackhuhu.commandsystem.api.backend.CommandFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;

import java.util.concurrent.CompletionStage;

@FunctionalInterface
public interface CommandFunction {
    /**
     * 调用函数,为后端方法下属方法,要传入指令帧来进行数据执行
     * @param frame 外部指令帧
     * @param command_input 指令被解析后的结果
     * @return 返回值
     */
    CompletionStage<DataObject> function(CommandFrame frame, DataObject command_input);

}
