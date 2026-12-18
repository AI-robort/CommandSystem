package org.blackhuhu.commandsystem.api.data.codec;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 自动注册编解码器类，使用独立的类级 {@link org.blackhuhu.commandsystem.api.util.version.Version} 选择实现。
 * 实现 {@link JavaDataCodec} 或 {@link LuaDataCodec}，两组按类型与格式版本各自选版。
 * 类型声明不按逻辑端分组。相同 id 和格式版本在两端必须使用兼容的字节布局。
 * 注册时只读取声明，首次转换才构造胜出的实现。defaultForJava 只适用于 Java 转换器。
 * 例如 {@code @Version("1.0.0") @RegisterDataCodec(id = "example:mesh")}。
 * 收到网络数据时只能查找本地已注册的类型，不能依据报文加载类。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterDataCodec {
    String id();

    /** 数据格式版本，必须为正数。与实现的 Version 独立，既有声明沿用格式 1。 */
    int version() default 1;

    /** 同一 Java 类有多个表示时，指定首次需要转换时采用的类型版本。 */
    boolean defaultForJava() default false;
}
