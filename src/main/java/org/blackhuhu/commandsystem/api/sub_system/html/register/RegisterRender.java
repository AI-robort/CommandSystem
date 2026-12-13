package org.blackhuhu.commandsystem.api.sub_system.html.register;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 无状态 RenderMethod 的注册描述，键空间独立于 CSS 属性处理器。
 * 客户端自动扫描经 CSS / 绘制注册入口登记；也可按注解类或手工工厂登记。
 * 不改变 RegisterRenderPass 的 CSS 属性工厂，不在注册时读取节点值或构建 RenderPass。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterRender {

    /** 共享方法键，同键先注册者胜。 */
    String[] value();

    /** 同一节点内的职责顺序，数值小的先画。 */
    int order() default 0;

    /** 能力引入版本，不得为空。 */
    String since();
}
