package org.blackhuhu.commandsystem.api.sub_system.html.input;

import org.blackhuhu.commandsystem.api.sub_system.html.file.component.Component;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 给 {@link Component.Instance} 的方法声明一个可由控制包绑定的行为键。
 * 可标记签名为 {@code public boolean 方法名(GuiInputFrame frame)} 的实例方法，方法名自定。
 * 首次装配某个组件类型时反射读取注解、校验签名并缓存方法信息。每个节点再把方法绑定到
 * 自己的组件实例，得到 {@link GuiActionHandler}。输入到达时直接调用 {@link GuiActionHandler#handle}。
 * 同一实例可以用不同的方法响应多个行为键。签名错误或同一类型有重复行为键时，
 * 装配诊断给出组件类型、行为键及方法名。
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface GuiAction {
    /** 控制包 keybindings.json 使用的稳定完整键，例如 {@code command_system:selector.details}。 */
    String value();
}
