package org.blackhuhu.commandsystem.api.sub_system.html.register;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * RegisterEvent —— 事件键注册注解。
 *
 * <p>标注在 {@link org.blackhuhu.commandsystem.api.sub_system.html.tree.event.EventKey} 实现类上：
 * 注册键 = html 属性键 = 分发键，不自动添加或剥除 on 前缀。
 * if、for 等划分键走 {@link RegisterScope}，工厂产物进入 Root 的监听表，
 * 不混入节点的普通事件表。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterEvent {

    /** 事件键（属性名，如 "click" 或 "onclick"）；两者互不作别名，同一键先注册者胜。 */
    String name();

    /**
     * 事件函数的有序 Lua 形参，必须为不重复的非保留标识符，无具名参数时为空。
     * HTML 编译时把该列表固定在源码对象上，注入函数与调用包装对象使用同一次登记的顺序。
     */
    String[] params() default {};

    /** 引入能力版本号（必填）。 */
    String since();
}
