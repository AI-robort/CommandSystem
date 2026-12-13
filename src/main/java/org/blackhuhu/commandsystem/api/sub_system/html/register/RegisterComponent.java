package org.blackhuhu.commandsystem.api.sub_system.html.register;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * RegisterComponent —— 组件（html 标签）注册注解。
 *
 * <p>标注在 {@link org.blackhuhu.commandsystem.api.sub_system.html.file.component.Component}
 * 实现类上：注解给出标签名，实现类提供渲染工厂、tick 与默认事件。注册键是标签名，
 * 同一标签先注册者胜。
 *
 * <p>组件自身需要划分作用域时，实现
 * {@link org.blackhuhu.commandsystem.api.sub_system.html.file.component.ScopeComponent}
 * 即自动成为作用域划分点；if、for 等属性划分键另走 {@link RegisterScope}，
 * 不注册为组件或普通事件。没有 scope id 时使用 tag:序号位置键。
 * 列表这类结构同样走本注解——例如注册 {@code li} 组件即可实现列表项排布。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterComponent {

    /** 组件名称（html 标签名，注册键，如 "input" / "li"）。 */
    String name();

    /** 引入能力版本号（必填——所有注册必须显式版本受控）。 */
    String since();
}
