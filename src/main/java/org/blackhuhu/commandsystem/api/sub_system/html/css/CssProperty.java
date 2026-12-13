package org.blackhuhu.commandsystem.api.sub_system.html.css;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.RenderPass;

/**
 * 单个 CSS 属性的注册处理能力，与
 * {@link org.blackhuhu.commandsystem.api.sub_system.html.register.RegisterRenderPass} 配对。
 *
 * <p>本接口处理一项属性值，不等同于保存整个声明块的 CssExecutor。
 * 属性处理器可跨节点复用，节点相关状态只能保存在目标节点或为它生成的 pass 中。
 * 选择器、规则容器和匹配栈不属于属性处理器。
 *
 * <p><b>注册期已知自身信息</b>：属性键与渲染顺序来自
 * {@link org.blackhuhu.commandsystem.api.sub_system.html.register.RegisterRenderPass}，
 * 工厂不再接收节点——它只需要知道“这次写入的值是多少”，不读取节点、不接触槽。
 */
public interface CssProperty {

    /**
     * 按声明值构建本属性的绘制 pass。
     *
     * <p>键与渲染顺序由注册注解给出，实现通常直接
     * {@code new RenderPass(key, order, render)}；选择器与节点状态已由调用方
     * 决出，本方法不重新匹配。值型属性可以返回 null，由节点的数据消费方使用
     * 已经赋入的声明。
     *
     * @param value 本属性的声明值
     * @return 该键的绘制 pass；值型属性返回 null
     */
    RenderPass renderFactory(String value);
}
