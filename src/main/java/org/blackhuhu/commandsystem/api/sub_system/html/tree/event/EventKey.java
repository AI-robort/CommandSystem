package org.blackhuhu.commandsystem.api.sub_system.html.tree.event;

/**
 * EventKey —— lua 函数键注册接口（注册键制）：与
 * {@link org.blackhuhu.commandsystem.api.sub_system.html.register.RegisterEvent}
 * 注解配对——注解标记类可被自动注册机制发现，实现本接口即声明自己是该事件键
 * （onclick 这类）的注册方。
 *
 * <p><b>不携带渲染器</b>：事件键的数据经槽的运行时源进入渲染，渲染由槽自己的
 * 工厂完成。装载器在编译期把事件表、事件数据单元与槽的源接到一起；本接口因此
 * 没有方法，只承担注册标记与键空间约束。
 *
 * <p>当声明的事件键命中节点属性时，装载方为该节点绑定事件执行体。
 * 事件由页面转交给对应的 Lua 调用帧，页面操作仍通过已注册的后端指令提交。
 *
 * <p><b>键约定（全系统唯一）</b>：注册键 = 属性键 = 分发键——html 写
 * {@code onclick="片段"} 或 {@code onclick:="调用表达式"}（尾冒号记号剥除后
 * 同键），装载进节点事件表，分发器同键查询。on 前缀魔法随之退役——键合法性
 * 由注册表声明。
 */
public interface EventKey {
}
