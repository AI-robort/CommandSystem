package org.blackhuhu.commandsystem.api.sub_system.html.tree.page;

import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;

/**
 * 由 {@link RegisterPageLua} 登记的页面载体，每个界面独立创建。
 * 页面绑定只提供来源上下文，不向脚本安装函数。页面修改通过已登记的后端指令完成。
 */
public interface PageLua {

    /** 绑定所属界面，创建临时 Ref 时沿用这一份上下文。 */
    void attach(RenderContext context);

    /** 幂等解绑，释放临时 Ref 和上下文引用，不得把在途指令转给其他界面。 */
    void detach();
}
