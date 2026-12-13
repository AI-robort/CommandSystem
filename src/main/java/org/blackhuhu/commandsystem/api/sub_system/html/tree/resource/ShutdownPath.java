package org.blackhuhu.commandsystem.api.sub_system.html.tree.resource;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * ShutdownPath —— 关闭路径注解：标注在 {@link Shutdownable} 实现类上，
 * <b>标识该类的关闭路径</b>。
 *
 * <p>与注册制解耦（<b>不经 register 传入</b>，无 key、无版本控制）：
 * {@link ShutdownManager#shutdownAll} 执行时<b>直接扫描类上的本注解</b>
 * 确定关闭路径——按 value 字符串自然序排序执行（路径序即关闭序；
 * 同值按注册序，未标注解的排在已标注之后）。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface ShutdownPath {

    /** 关闭路径（如 "1.fileWeb" / "2.webManager"——序号前缀即排序惯例）。 */
    String value();
}
