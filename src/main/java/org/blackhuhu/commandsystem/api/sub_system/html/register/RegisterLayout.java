package org.blackhuhu.commandsystem.api.sub_system.html.register;

import org.blackhuhu.commandsystem.api.sub_system.html.layout.LayoutPhase;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * RegisterLayout —— 排布字段注册注解（所有排布字段共用这一个注解）。
 *
 * <p>标注在 {@link org.blackhuhu.commandsystem.api.sub_system.html.layout.LayoutStep} 实现类上：
 * {@code display}、{@code width}、{@code height}、{@code margin}、{@code padding}、
 * {@code position}、{@code x}、{@code flow} 等字段全部走本注解，不单独设注解。
 *
 * <p>注册项由 {@code (phase, key, order)} 确定：阶段决定大顺序，同一阶段内按
 * {@code order} 升序，同一键先注册者胜。编译期按盒子实际出现的排布键取方法集合，
 * 编成执行计划。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterLayout {

    /** 排布字段名，如 {@code {"display"}} 或 {@code {"width", "height"}}；同一键先注册者胜。 */
    String[] value();

    /** 所属阶段，决定大顺序。 */
    LayoutPhase phase();

    /** 同阶段内的执行顺序，值小的先执行；默认 0。 */
    int order() default 0;

    /** 引入能力版本号（必填）。 */
    String since();
}
