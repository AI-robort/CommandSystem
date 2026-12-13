package org.blackhuhu.commandsystem.api.sub_system.html.register;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * RegisterRenderPass —— 渲染数据方法注册注解。
 *
 * <p>标注在 {@link org.blackhuhu.commandsystem.api.sub_system.html.css.CssProperty} 实现类上：
 * 一个类可以处理一个或多个渲染键（{@code color} / {@code background} / …），
 * 每个键在匹配后产出一份 {@code RenderPass}。{@code color} 不是独立注解，
 * 它只是本域的一个注册键。
 *
 * <p>{@link #order()} 决定同一节点内该键的渲染顺序（对应
 * {@code RenderPass#priority()}），值小的先画。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterRenderPass {

    /** 渲染键，如 {@code {"color"}} 或 {@code {"color", "background"}}；同一键先注册者胜。 */
    String[] value();

    /** 同节点内的渲染顺序，值小的先画；默认 0。 */
    int order() default 0;

    /** 引入能力版本号（必填）。 */
    String since();
}
