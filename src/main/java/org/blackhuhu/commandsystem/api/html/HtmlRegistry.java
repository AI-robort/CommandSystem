package org.blackhuhu.commandsystem.api.html;

import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.module.Module;
import java.util.Optional;

/**
 * HTML 作为共享 GUI 子模块与独立渲染层分别以 html 注册。
 * 创建层时从业务快照的 html.path 读取文件入口，html.data 是可选的初始业务快照。
 */
public interface HtmlRegistry extends Module {
    String KEY = "html";
    /** 只返回该上下文实际装入的页面，关闭后、缺层或仅编号相同时均为空。 */
    Optional<HtmlPage> page(RenderContext context);
}
