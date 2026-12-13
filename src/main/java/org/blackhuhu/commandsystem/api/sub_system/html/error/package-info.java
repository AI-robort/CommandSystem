/**
 * HTML 运行时错误处理。
 *
 * <p>{@link org.blackhuhu.commandsystem.api.sub_system.html.error.ErrorHandler} 实现即声明某错误码的
 * 处理器，{@link org.blackhuhu.commandsystem.api.sub_system.html.error.RegisterErrorHandler} 标记其可被发现。
 * 处理器全局单实例、必须无状态：数据与动作全部经
 * {@link org.blackhuhu.commandsystem.api.sub_system.html.error.ErrorContext} 传入。
 *
 * <p>边界是点状运行时错误（一次调用、一条声明、一帧绘制）；装载事务级失败
 * （整页解析失败、保留上次成功状态）不归处理器管。未注册的错误码落默认处理器：
 * 报告并继续。
 */
package org.blackhuhu.commandsystem.api.sub_system.html.error;
