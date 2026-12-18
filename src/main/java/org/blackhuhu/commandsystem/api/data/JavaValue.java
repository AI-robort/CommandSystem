package org.blackhuhu.commandsystem.api.data;

/**
 * Java 表示。直接写入 Java 对象时保留非空原始引用，包括没有注册转换器的对象。
 * 实现类 {@code util.data_object.java.JavaValue<T>} 提供 {@code JavaValue(T value)} 构造器。
 * 原始对象的生命周期归调用方管理。原始引用不增加权限，不能用作授权范围。
 *
 * <p>原始可变对象的内部修改不触发断链。修改后必须重新 put，再使用其他表示。
 * 协议解码产生的可变 Java 数据按编解码契约隔离，不能经返回值修改缓存的快照。
 */
public non-sealed interface JavaValue<T> extends Value {
    /** 原始引用保持身份。解码的可变数据返回独立副本，嵌套的受管 DataObject 仍允许按键更新。 */
    T value();
}
