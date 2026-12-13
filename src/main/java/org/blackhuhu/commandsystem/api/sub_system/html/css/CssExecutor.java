package org.blackhuhu.commandsystem.api.sub_system.html.css;

import java.util.Map;

/**
 * CSS 声明块执行器的只读接口：查询选择器之后的大括号内容，可由多个规则共享同一对象。
 *
 * <p>声明键和值的装载及传递统一由 CSS 内部实现推进，不通过本接口提供 apply
 * 或其他写入口。文件上下文、节点私有样式装载栈及生效结果归身份的内部实现，
 * 不留在共享执行器中；外部通过 CssIdentity 查询已发布的生效声明及修改戳，
 * 不负责搬运中间数据。本接口不保存当前节点、选择器游标或匹配栈，
 * 不负责动态求值、渲染数据应用或绘制。
 */
public interface CssExecutor {

    /**
     * 声明块全部键和值的只读快照，不暴露内部可变表。
     * 选择器不存于本表，动态值不在读取时求值；此表不是节点层叠后的生效结果。
     */
    Map<String, String> declarations();
}
