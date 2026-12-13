/**
 * 页面操作和所属界面的绑定契约。
 *
 * <p>{@link org.blackhuhu.commandsystem.api.sub_system.html.tree.page.PageVm} 提供文本、图源、
 * 样式、结构和弹窗操作。页面宿主按来源选择对应的页面，不能改投当前前台页面。
 * {@link org.blackhuhu.commandsystem.api.sub_system.html.tree.page.RegisterPageLua} 标记页面载体，
 * 载体的生命周期与页面一致。绑定本身不向 Lua 核心安装任何函数。
 *
 * <p>Lua 通过后端指令发起页面操作。反方向的调用由
 * {@link org.blackhuhu.commandsystem.api.sub_system.html.tree.page.PageLua} 为每个作用域创建的
 * {@link org.blackhuhu.commandsystem.api.sub_system.html.tree.page.HtmlLua} 统一提交。
 */
package org.blackhuhu.commandsystem.api.sub_system.html.tree.page;
