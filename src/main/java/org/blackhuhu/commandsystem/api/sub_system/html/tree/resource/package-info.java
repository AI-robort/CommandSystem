/**
 * HTML 资源登记与统一关闭。
 *
 * <p>{@link org.blackhuhu.commandsystem.api.sub_system.html.tree.resource.Shutdownable} 让每个执行器、
 * 管理器自带关闭方法，经 {@link org.blackhuhu.commandsystem.api.sub_system.html.tree.resource.ShutdownManager}
 * 登记后由管理器统一调用；关闭路径由类上的
 * {@link org.blackhuhu.commandsystem.api.sub_system.html.tree.resource.ShutdownPath} 声明，
 * 按路径自然序执行，个体不自己寻找关闭时机。
 *
 * <p>关闭实现必须幂等：重复关闭无副作用。本包只规定登记与关闭顺序，
 * 不规定各资源的具体释放动作，也不参与页面的装载、绘制或更新。
 */
package org.blackhuhu.commandsystem.api.sub_system.html.tree.resource;
