package org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua;
import org.blackhuhu.commandsystem.api.backend.CommandFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

public interface luaRef {

    /**
     * 取得外部指定的 luaID。
     * 未指定时返回 empty。
     */
    String getLuaID();

    /**
     * 取得当前 Lua 入口文件的逻辑路径。
     */
    String getPath();

    /**
     * 调用根代码页的函数。
     */
    CompletionStage<DataObject> call(
            String function,
            DataObject input
    );

    /**
     * 继承外部指令帧调用函数。
     */
    CompletionStage<DataObject> call(
            CommandFrame frame,
            String function,
            DataObject input
    );

    /**
     * 按 import 别名路径调用下属代码页的函数。
     */
    CompletionStage<DataObject> call(
            List<String> imports,
            String function,
            DataObject input
    );

    /**
     * 继承外部指令帧调用下属代码页的函数。
     */
    CompletionStage<DataObject> call(
            CommandFrame frame,
            List<String> imports,
            String function,
            DataObject input
    );

    /**
     * 读取实例私有数据。
     */
    CompletionStage<Optional<ValueContainer>> get(String key);

    /**
     * 读取实例私有数据并监听变化。
     */
    CompletionStage<Optional<ValueContainer>> get(
            String key,
            DirtyMarkTransfer dirty
    );

    /**
     * 修改实例私有数据。
     */
    CompletionStage<Void> put(String key, DataObject value);

    /**
     * 判断实例是否已经销毁。
     */
    boolean isDestroyed();

    /**
     * 销毁实例及其所属的全部运行帧和挂起帧。
     */
    CompletionStage<Void> destroy();
}