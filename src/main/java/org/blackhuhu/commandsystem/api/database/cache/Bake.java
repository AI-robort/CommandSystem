package org.blackhuhu.commandsystem.api.database.cache;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 《数据库.md》构建依赖图 · 第二批 · Bake 注解（{@code annotation}）。
 * 用于标识参与集中烘焙的句柄方法，数据库注册表据此收集声明。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Bake {
}
