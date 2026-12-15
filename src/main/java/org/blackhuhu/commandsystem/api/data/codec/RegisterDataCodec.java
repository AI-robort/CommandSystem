package org.blackhuhu.commandsystem.api.data.codec;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 自动注册编解码器类，使用独立的类级 {@link org.blackhuhu.commandsystem.api.util.version.Version} 选择实现。
 * 实现 {@link JavaDataCodec} 或 {@link LuaDataCodec}，由接口确定转换方向。
 * 同一类可实现两组接口，Java 类型必须一致。两组分别按类型、格式版本和接口选版，
 * 允许不同类提供同一类型的两组转换。注册时只读取声明，首次实际转换才构造对应实现。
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
