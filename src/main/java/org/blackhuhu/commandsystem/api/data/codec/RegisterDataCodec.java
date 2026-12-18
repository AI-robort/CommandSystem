package org.blackhuhu.commandsystem.api.data.codec;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 自动注册编解码器类，使用独立的类级 {@link org.blackhuhu.commandsystem.api.util.version.Version} 选择实现。
 * 实现 {@link JavaDataCodec} 或 {@link LuaDataCodec}，两组按类型与格式版本各自选版。
 * 类型声明不按逻辑端分组。相同 id 和格式版本在两端必须使用兼容的字节布局。
 * 注册时只读取声明，首次转换才构造胜出的实现。
 * 例如 {@code @Version("1.0.0") @RegisterDataCodec(id = "example:mesh", javaType = Mesh.class)}。
 * 收到网络数据时只能查找本地已注册的类型，不能依据报文加载类。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
public @interface RegisterDataCodec {
    String id();

    /** 数据格式版本，必须为正数。与实现的 Version 独立，既有声明沿用格式 1。 */
    int version() default 1;

    /**
     * 允许自动写出原始 Java 引用的 Java 运行时类，必须与 JavaDataCodec 的类型一致。
     * 仅按原始引用的确切类匹配，不匹配子类、接口或数值扩宽后的类。
     * 默认 void.class 表示不自动写出原始 Java 引用。仅实现 LuaDataCodec 时必须省略或使用默认值。
     * 按协议键及格式版本各自选版后，同一 Java 类只能指定一个自动写出格式。
     * 多个胜出格式声明同一个 Java 类时拒绝装配，其他格式仍可省略本项并按 DataType 显式使用。
     */
    Class<?> javaType() default void.class;
}
