package org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua;

import org.blackhuhu.commandsystem.api.subsystem.lua.LuaFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/**
 * 当前账号下的一个 Lua 实例。多参数和返回值按位置排列，显式 nil 占一个位置。
 * 调用方只提供目标函数、可选的导入路径和脚本实参。
 */
public interface luaRef {
    /** 创建来源只记录首次建立方式，与 ID 是否指定以及是否保存到世界无关。 */
    enum Creation { MANUAL, AUTOMATIC }

    String getCreation();

    /**
     * 取得本账号内的实例标识。申请时未提供标识，由 Lua 系统分配。
     */
    String getLuaID();

    /**
     * 取得当前 Lua 入口文件的逻辑路径。
     */
    String getPath();

    /**
     * 调用根代码页的函数。
     */
    CompletionStage<List<ValueContainer>> call(
            String function,
            List<ValueContainer> args
    );

    /**
     * 按 import 别名路径调用下属代码页的函数。
     */
    CompletionStage<List<ValueContainer>> call(
            List<String> imports,
            String function,
            List<ValueContainer> args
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

    /** 按登记顺序返回本实例仍未结束的帧的只读列表。 */
    List<LuaFrame> getFrames();

    /**
     * 取消本实例的一次调用。成功时原调用以 CancellationException 结束。
     * 帧不属于本实例、已结束或已取消时返回 false。
     */
    CompletionStage<Boolean> cancel(UUID callId);

    /**
     * 判断实例是否已经销毁。
     */
    boolean isDestroyed();

    /**
     * 销毁实例及其所属的全部运行帧和挂起帧。
     */
    CompletionStage<Void> destroy();
}
