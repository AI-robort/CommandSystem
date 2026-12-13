package org.blackhuhu.commandsystem.api.sub_system.html.file.scope;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderRoot;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.NodeWatch;

/**
 * 可注册的分域监听工厂。注册执行器无状态、可共享；每次调用必须创建独立的监听实例。
 *
 * <p>解析器只保存工厂与声明原文，不在解析时调用本方法。创建监听时传入所属 Root
 * 和编译宿主，调用 Lua 时使用 {@link RenderRoot#lua()}。
 * 此时运行期节点尚未装载，不得提前读取监听的 host()。
 * 表达式的语法与语义由实现决定，框架不预设条件、循环或 Lua 求值规则。
 */
@FunctionalInterface
public interface ScopeMethod {

    /** 创建本 Root 私有的监听；key 是注册属性名，expression 是未经处理的属性值。 */
    NodeWatch create(String key, String expression, RenderRoot root, CompiledTree.Node host);
}
