package org.blackhuhu.commandsystem.api.sub_system.html.tree.page;

import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.sub_system.html.file.CompiledFile;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library.LuaCodePage;

/**
 * 由 {@link RegisterPageLua} 登记的页面载体，每个界面独立创建。
 * 负责把本页来源绑定到各作用域的 {@link HtmlLua}，不向脚本安装函数。
 * 页面修改通过已登记的后端指令完成。
 */
public interface PageLua {

    /** 绑定所属界面，创建临时 Ref 时沿用这一份上下文。 */
    void attach(RenderContext context);

    /** 绑定同一界面的内部页面操作入口，不向脚本导出页面方法。 */
    void attach(PageVm vm);

    /**
     * 在所属运行库的安全边界为本次作用域装配唯一的 Lua 调用入口。
     * 新建时 previous 为 null，每个实例独立创建临时 Ref。重复模板、循环项和导入页
     * 可以共用代码页，不能共用其他作用域的 Ref 或调用入口。
     * 临时 Ref 继承本页的 RenderContext，使用本端已有的 Lua 核心和多线程执行器。
     *
     * <p>更新时只接受本作用域的旧入口。页面来源、逻辑作用域和目标文件兼容时，
     * 必须复用原 LuaRef 对象及其私有值和调用队列，不能新建 Ref 后复制字段代替。
     * 单纯的数据、CSS、排布变化无需重新绑定。兼容的脚本热更新可产生新的事件绑定，
     * 返回的入口须与 previous 满足 {@link HtmlLua#sharesRefWith}。
     * 作用域新增或导入目标不兼容时按新作用域装配，previous 传 null。
     *
     * <p>候选构建只准备本版绑定，不能提前切换当前入口或改写原 Ref 的业务值。
     * 两版各自使用冻结的绘制数据。旧版仍按其事件表分发，新版发布后才接收新事件。
     * 失败仅撤销候选的持有，已接收的调用帧继续使用提交时的版本。
     *
     * @param file 本文件已成功编译的快照，包含事件源码及 Lua 依赖
     * @param codePage 该快照在本页所属运行库中成功装载的代码页
     * @param previous 本作用域的上一次绑定，首次装配传 null
     * @return 交给当前作用域持有的调用入口
     * @throws IllegalArgumentException 文件与代码页不对应，或旧入口属于其他来源
     * @throws IllegalStateException 页面未绑定、已关闭或当前不在装配边界
     */
    HtmlLua bind(CompiledFile file, LuaCodePage codePage, HtmlLua previous);

    /** 幂等解绑，关闭本页全部调用入口，释放临时 Ref 和上下文引用，不得把在途指令转给其他界面。 */
    void detach();
}
