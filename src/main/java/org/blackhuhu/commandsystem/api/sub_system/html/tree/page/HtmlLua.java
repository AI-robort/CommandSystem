package org.blackhuhu.commandsystem.api.sub_system.html.tree.page;

import org.blackhuhu.commandsystem.api.sub_system.html.file.scope.LuaEventSource;
import org.blackhuhu.commandsystem.api.sub_system.html.input.GuiInputFrame;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaFrame;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.ValueContainer;

import java.util.List;
import java.util.Map;

/**
 * 一个 HTML 作用域调用 Lua 的统一入口。由 {@link PageLua#bind} 在装载作用域时创建，
 * 内部绑定该界面的来源上下文、私有 Ref、文件快照及其导入关系。共享组件、模板和注册表不持有本对象。
 *
 * <p>调用只提交到所属端的执行器。接收时固定函数、值节点、版本和实参快照，
 * 立即返回 {@link LuaFrame}。同一 Ref 按提交顺序执行，不阻塞输入、绘制或其他 Ref。
 * 调用期间沿用原 GuiVM 身份，调用方不能通过参数指定界面、账号或其他 Ref。
 * 执行期错误由帧报告，持有树视图时不得阻塞等待帧完成。返回的帧用于查询结果和取消，
 * 组件不能借帧的归属信息绕过本入口提交其他调用。
 *
 * <p>下列调用在入口关闭、页面已失效或脚本尚未就绪时抛出 {@link IllegalStateException}。
 * 目标或参数不合法时在提交前抛出 {@link IllegalArgumentException}，不创建排队请求。
 */
public interface HtmlLua extends AutoCloseable {
    /**
     * 判断两个仍有效的入口是否绑定同一个存活的 LuaRef 对象，不暴露底层 Ref。
     * 仅有相同的文件、代码页、refKey 或运行期编号均不足以成立。
     * 该查询不读取 Lua 表，不触发装载，也不增加引用持有。
     * @return 两个入口仍有效且绑定同一对象时为 true，任一入口失效或 other 为 null 时为 false
     */
    boolean sharesRefWith(HtmlLua other);

    /**
     * 调用组件内联事件。只接受当前文件快照持有的源码对象，按对象身份核对归属，
     * 再用 {@link LuaEventSource#functionKey()} 定位生成的函数。不能仅凭可复用的整数编号调用。
     *
     * <p>按 {@link LuaEventSource#params()} 的声明顺序取得具名参数，缺项保留 nil 位置。
     * 若 {@link GuiInputFrame#arguments()} 提供 input 数据，将其作为首个变参。
     * 提交时复制参数，不保留分发器的临时映射。
     */
    LuaFrame call(LuaEventSource event, Map<String, ?> arguments);

    /** 调用该作用域的页面函数。函数名为单个标识符，不接受源码、数字事件键或点分表达式。 */
    LuaFrame call(String function, ValueContainer... arguments);

    /**
     * 调用导入文件的导出函数。aliases 是从本文件开始的有序 Lua 导入别名链。
     * 空链表示本页，路径中每一步均须已声明。经不同路径到达同一页时绑定各自的私有值节点。
     * 不接受磁盘路径，也不在调用中读取或编译文件。
     */
    LuaFrame call(List<String> aliases, String function, ValueContainer... arguments);

    /** 在所属 Lua 片段或库安全边界读取本作用域的业务字段。缺失时返回空值容器。 */
    ValueContainer value(String key);

    /** 本作用域业务值的版本，供更新阶段与已取得的数据快照核对。 */
    long valueStamp();

    /**
     * 幂等解除本入口的持有。旧版本退役或候选撤销时，仅释放该版本独占的绑定。
     * 仍由其他版本持有的 Ref、监听和兼容组件状态继续有效。最后一个持有者退出时，
     * 按 Ref 生命周期关闭临时实例，不关闭共享代码页或端内核心。
     */
    @Override
    void close();
}
