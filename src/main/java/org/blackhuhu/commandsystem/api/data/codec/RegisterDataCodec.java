package org.blackhuhu.commandsystem.api.data.codec;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 自动注册编解码器类，使用独立的类级 {@link Version} 选择实现。
 * 普通字段实现 {@link JavaDataCodec} 或 {@link LuaDataCodec}，两组按类型与格式版本各自选版。
 * 整对象格式实现 {@link DataCodecRegistry.Binary}，使用
 * {@code @RegisterDataCodec(id = "commandsystem:object", javaType = DataObject.class)}，
 * 其中 DataObject 为 {@link DataObject}。仅此契约能登记该结构键。
 * 协议列表使用 commandsystem:list 和 List.class，实现同一 Binary 接口，按位置读写 ValueContainer。
 * 两种结构分别按版本选取。显式空值仍由结构协议处理。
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
     * 允许自动写出的 Java 类。普通字段须与 JavaDataCodec 的泛型一致。
     * 普通类型按运行时类精确匹配，不推断子类、接口或数值扩宽。
     * 整对象声明同时匹配项目的 DataObject 实现，允许通过 put(Map) 保存的子对象自动写出。
     * 普通 Map 和 List 不因此自动转换。
     * 默认 void.class 表示不自动写出原始 Java 引用。仅实现 LuaDataCodec 时必须省略或使用默认值。
     * 按协议键及格式版本各自选版后，同一 Java 类只能指定一个自动写出格式。
     * 多个胜出格式声明同一个 Java 类时拒绝装配，其他格式仍可省略本项并按 DataType 显式使用。
     */
    Class<?> javaType() default void.class;
}
