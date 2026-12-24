package org.blackhuhu.commandsystem.api.subsystem.html.lua;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;

import java.util.List;
import java.util.concurrent.CompletionStage;

/**
 * HTML 调用 Lua 的统一入口。一个嵌入对象绑定一处脚本及其页面作用域，
 * 由所属 {@link luaRef} 提供私有数据和函数表。调用方无需传入函数名、身份或调用帧。
 * 公共模板可以共享源码，不能在不同页面或循环项间共享已绑定的调用入口。
 */
@FunctionalInterface
public interface LuaEmbedding {
    /**
     * 向绑定的脚本异步提交一次调用。调用方不应在渲染或输入线程阻塞等待结果。
     * 节点移除、绑定替换或页面关闭后，旧入口的后续调用以异常结束，不能转交给新节点。
     *
     * @param data 提交时取得字段快照，作为一个 Lua 表参数传入
     * @return 按原顺序保留显式 nil 的结果列表，无返回值时为空列表。提交或执行失败时异步异常完成
     */
    CompletionStage<List<ValueContainer>> call(DataObject data);
}
