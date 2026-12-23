package org.blackhuhu.commandsystem.api.subsystem.lua;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.LuaFunction;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;
import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.Prototype;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** 后端持有的本端 Lua 核心。仅供框架装配，共享编译结果，账号分别持有各自的闭包。 */
@ApiStatus.Internal
public interface LuaKernel extends BackendMethod {
    String KEY = "lua";

    /** 在当前运行期内绑定一次具体逻辑端与本端已选版的宿主入口。装配时不实例化宿主。 */
    void bind(Side side, Map<String, ? extends Supplier<LuaFunction>> hosts);

    /** 取得已绑定的逻辑端。未装配或已关闭时拒绝使用。 */
    Side side();

    /** 编译文件网交付的 UTF-8 源码。路径用于诊断，不在此读盘或运行脚本。 */
    Prototype compile(String path, String source);

    /**
     * 在一个账号的环境内初始化页面，传入同一账号已装配的依赖页。调用方在整组成功后发布。
     * @throws LuaError 顶层执行出错、挂起或超过执行限额
     */
    Image assemble(String path, Prototype prototype, Map<String, Image> imports) throws LuaError;

    /** 一页在当前账号、当前版本的执行环境。不得保存到世界或交给其他账号。 */
    @FunctionalInterface
    interface Image {
        /** 为一次调用准备独立的协程和私有字段工作副本，运行由片段的持有方推进。 */
        LuaSlice prepare(String function, List<ValueContainer> arguments, DataObject fields);
    }
}
