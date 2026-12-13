/**
 * 结构监听与数据源属于页面的逻辑实例。来源通知只登记下一批需要更新的目标。
 * 更新帧通过订阅取得本批所需值，绘制槽只持有对应版本的不可变快照。
 * 后续来源更新不能改变正在显示的文字、样式、窗口或画布。
 *
 * <p>NodeWatch 的结构变更只影响候选树。活动数据源、监听器及 Lua 对象必须遵循所属线程规则。
 */
package org.blackhuhu.commandsystem.api.sub_system.html.tree.data;
