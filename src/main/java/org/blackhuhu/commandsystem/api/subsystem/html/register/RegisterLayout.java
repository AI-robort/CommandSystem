package org.blackhuhu.commandsystem.api.subsystem.html.register;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.LayoutMethod;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 与类上直接声明的 {@link Version} 配合，按排布方法键选出 {@link LayoutMethod} 实现。 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
public @interface RegisterLayout {
    /** {@return 排布步骤键，由组件或生效的 CSS 属性引用} */
    String value();

    /** {@return 影响本步骤的参数键} 例如文本测量依赖 text 和 font-size，不依赖 color。 */
    String[] dependsOn() default {};

    /** {@return 是否在子节点排布后执行} 默认先确定约束，依赖子节点尺寸的步骤置为 true。 */
    boolean afterChildren() default false;

    /** {@return 同一节点、同一阶段的执行顺序} 升序执行，值相同按键排序。 */
    int order() default 0;
}
