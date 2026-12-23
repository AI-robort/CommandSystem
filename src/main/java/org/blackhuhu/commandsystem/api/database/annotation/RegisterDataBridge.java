package org.blackhuhu.commandsystem.api.database.annotation;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 数据保存类直接声明的异步实例方法。依次接收 DataTable、DataObject 和可选的
 * DirtyMarkTransfer，返回 CompletionStage&lt;DataObject&gt;。随所属类选版和分端。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface RegisterDataBridge {
    /** 存储内的操作键。省略时使用方法名，与句柄对外返回的键相互独立。 */
    String value() default "";
}
