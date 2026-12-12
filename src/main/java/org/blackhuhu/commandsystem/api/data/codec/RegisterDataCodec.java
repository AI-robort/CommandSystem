package org.blackhuhu.commandsystem.api.data.codec;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 自动注册编解码器类，使用独立的类级 {@link org.blackhuhu.commandsystem.api.util.version.Version} 选择实现。
 * 注册类须实现 JavaDataCodec，首次转换时实例化。
 * 例如 {@code @Version("1.0.0") @RegisterDataCodec(id = "example:mesh")}。
 * 自动登记使用数据格式第 1 版，格式版本与实现版本独立。
 * 收到网络数据时只能查找本地已注册的类型，不能依据报文加载类。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterDataCodec {
    String id();

    /** 同一 Java 类有多个表示时，指定自动写入采用的类型版本。 */
    boolean defaultForJava() default false;
}
