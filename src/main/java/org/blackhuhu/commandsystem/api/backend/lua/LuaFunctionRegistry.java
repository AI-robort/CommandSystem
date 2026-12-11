package org.blackhuhu.commandsystem.api.backend.lua;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;
import org.blackhuhu.commandsystem.util.Side;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/**
 * 本端 Lua 核心的宿主方法表。自动注册桥和手动登记共用此入口。
 * 同一前缀下按函数名区分，例如 {@code command.exec} 和 {@code command.template}。
 * 初次装配时由核心按逻辑端、调用权限和目标线程安装本地入口或转发桩。
 * 运行期间的变更在安全装配边界统一生效，失败保留原有绑定。脚本不能直接访问 Java 宿主实例。
 */
public interface LuaFunctionRegistry {
    /**
     * 登记一个脚本入口。前缀和名称分别为单个 Lua 标识符，区分大小写，不能占用保留名。
     * 多个宿主可共用前缀。同端同名冲突须先由注册桥按版本选出唯一声明，不能靠扫描顺序覆盖。
     * 自动注册时仅绑定本端宿主，不得捕获某个账号、Ref 或调用帧。
     *
     * @param prefix 顶层函数表名
     * @param name 表内函数名
     * @param runSide 真实执行端，COMMON 在两端分别就地执行
     * @param runThread 本地 Java 方法的执行线程
     * @param handler 已适配的方法入口，调用时才接收本次上下文
     * @throws IllegalArgumentException 名称无效、路径重复或端与线程声明不兼容
     */
    void register(String prefix, String name, Side runSide, LuaCallable.RunThread runThread, Handler handler);

    /** 移除指定入口。注销生效前已开始的调用可完成，后续不能通过缓存的旧函数绕过注销。未登记时返回 false。 */
    boolean unregister(String prefix, String name);

    /** 本端已登记的函数名只读快照。未知前缀返回空集，登记本身不授予脚本调用权限。 */
    Set<String> byPrefix(String prefix);

    /**
     * 普通 Java 方法经注册桥适配后的统一签名，也是 {@link LuaCallable#factory()} 工厂的返回类型。
     * 参数和结果都是按位置排列的不可变快照，保留中间和末尾的 nil。空列表表示零个返回值。
     */
    @FunctionalInterface
    interface Handler {
        /**
         * 同步结果可以返回已完成的阶段。尚未完成时执行器挂起当前帧，完成后恢复原协程。
         * 不允许阻塞等待。方法异常和等待超时交给 Lua 的错误处理机制，可由 pcall 捕获。
         * 完成回调只交付结果，不在回调线程直接执行 Lua。
         */
        CompletionStage<List<DataValue>> invoke(Context context, List<DataValue> arguments);
    }

    /**
     * 宿主按本次调用绑定的上下文，不占 Lua 参数位。接收转发时由本端重新校验并建立，
     * 不接受脚本提供的账号或运行时句柄。不能跨调用缓存上下文。
     */
    interface Context {
        /** 请求发起的逻辑端。 */
        Side source();

        /** 所属脚本调用的持久标识。一次脚本调用可以有多次独立的宿主等待。 */
        UUID callId();

        /** 仅在所属 Lua 帧中提供本地 Ref。转发接收端或 Minecraft 主线程返回空。 */
        Optional<LuaRef> ref();

        /** 当前调用有权访问的本端数据库。服务端已经绑定账号。 */
        DatabaseRegistry database();

        /** 沿用当前调用身份和权限提交后端指令，返回统一的 code、message、data 回执。 */
        CompletionStage<DataObject> execute(String input);
    }
}
