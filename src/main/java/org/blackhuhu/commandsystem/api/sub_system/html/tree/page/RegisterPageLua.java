package org.blackhuhu.commandsystem.api.sub_system.html.tree.page;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 在 {@link PageLua} 实现类上声明页面载体的注册名和引入版本。
 * 页面实例绑定自己的渲染上下文，此登记不参与 Lua 宿主函数收集。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterPageLua {

    /** 页面载体的注册名。 */
    String name();

    /** 引入能力版本号（必填——所有注册必须显式版本受控；manifest 的 requires 据此协商）。 */
    String since();
}
