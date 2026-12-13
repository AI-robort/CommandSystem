package org.blackhuhu.commandsystem.api.sub_system.html.register;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 注册 if、for 等模板划分键；实现类须实现 ScopeMethod 并提供无参构造器。
 * 注册表保存无状态共享工厂；每个 Root 由该工厂创建自己的 NodeWatch，
 * 不在扫描时创建监听，也不复用其他 Root 的监听或普通节点事件。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterScope {

    /** 分域属性名；统一转小写，与其他 HTML 主域共用键空间。 */
    String name();

    /** 引入能力版本号。 */
    String since();
}
