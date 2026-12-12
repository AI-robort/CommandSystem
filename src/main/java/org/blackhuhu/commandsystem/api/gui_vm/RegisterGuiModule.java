package org.blackhuhu.commandsystem.api.gui_vm;

import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.util.version.Version;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 声明仅在客户端装配的 GUI 直属子模块。注册类须实现 {@link Module}，有可访问的
 * 无参构造器，并直接声明 {@link Version}。注册桥按模块键选出版本后，通过
 * {@link GuiRegistry#registerGuiModule} 登记句柄。
 *
 * <p>同一客户端可以在多个界面之间共享模块提供的资源。模块可独立于渲染层存在，
 * 即使键相同也不会自动创建或选中 {@link RegisterRenderLayer} 声明的层。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterGuiModule {
    /** 供 {@link Module#has} 和 {@link Module#get} 查询的非空白模块键。 */
    String key();
}
