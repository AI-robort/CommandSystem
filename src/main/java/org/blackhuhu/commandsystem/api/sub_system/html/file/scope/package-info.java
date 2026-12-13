/**
 * 作用域模板、分域方法及事件源码。
 *
 * <p>显式 {@code scope="id"}、组件类型、内置 slot 或 import 标签和已登记的分域属性均可划分作用域。
 * 显式 id 在同一文件内忽略大小写且必须唯一，不得含空白、冒号或 @，与 CSS 元素 id 分开管理。
 * 分域指令从普通属性表中移除，原始表达式绑定到对应的监听工厂。
 *
 * <p>宿主元素属于父作用域。其内容生成可复用的
 * {@link org.blackhuhu.commandsystem.api.sub_system.html.file.scope.CompiledTree}，
 * 根据展开结果对应零个或多个子 Root。主模板单独保存，内部模板使用位置键和可选的 id 别名。
 *
 * <p>事件声明使用 {@link org.blackhuhu.commandsystem.api.sub_system.html.file.scope.LuaEventSource}
 * 保存事件键、编号、形参和函数体。模板节点与文件事件列表共享同一个源码单元，
 * 编译后按编号的十进制字符串键导出事件函数。调用入口只由运行时作用域持有。
 */
package org.blackhuhu.commandsystem.api.sub_system.html.file.scope;
