package org.blackhuhu.commandsystem.api.sub_system.html.tree.update;

/**
 * 在候选树上执行一次整页排布。遍历全部作用域、节点与盒子，处理父子约束和兄弟位置。
 * 重载森林仅限制更新帧的同步范围，不截断整页排布。
 *
 * <p>仅写本批几何及依赖几何的滚动、裁剪与命中数据，不执行绘制或业务事件。
 * 返回后由协调方调用 {@link HtmlLayoutFrame#complete()}，异常时交给本批的
 * {@link org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderTreeBuffer.Pending#fail}。
 */
@FunctionalInterface
public interface HtmlLayoutPass {
    void layout(HtmlLayoutFrame frame);
}
