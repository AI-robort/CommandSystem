package org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html;

import org.blackhuhu.commandsystem.api.subsystem.html.register.RegisterCss;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderFunction;
import org.blackhuhu.commandsystem.api.subsystem.html.render.RenderValues;

import java.util.List;

/**
 * {@link RegisterCss} 登记的共享属性方法。框架按属性键处理选择器、继承和优先级。
 * 同一属性依次采用组件默认值、匹配的 CSS、标签直接指定的值，后者覆盖前者。
 * 更新帧只为生效值准备渲染函数，不能替换组件固有的绘制项。
 *
 * @param <T> 不可变的参数类型，供 {@link RenderValues#get} 按类型读取
 */
public interface CssProperty<T> {
    /**
     * 静态声明可预先转换并共享，实例绑定值变化时按相同规则转换。
     * 百分比等依赖排布的值须保留单位，实际尺寸由排布方法确定。
     *
     * @param value 已按声明优先级选出的单个属性值
     * @return 非空的参数值，例如颜色可返回 ARGB 整数
     * @throws IllegalArgumentException 本属性不接受该值
     */
    T compute(String value);

    /**
     * 将本属性的生效值转换为渲染函数。静态结果可由文件节点共享。
     * 由属性直接提供绘制项，同一项只进入最终列表一次。
     * 交互状态引起的变化只更新对应虚拟节点，覆盖解除后复用文件节点的结果。
     * 函数从调用参数读取节点数据和区域，不能在共享结果中捕获页面或节点实例。
     *
     * @param value {@link #compute} 返回的属性值
     * @return 与组件相同的只读函数列表。绘制型属性提供一个渲染函数，
     *         仅提供参数或参与排布的属性返回空列表
     */
    List<RenderFunction> render(T value);
}
