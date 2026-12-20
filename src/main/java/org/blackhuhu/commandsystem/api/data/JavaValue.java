package org.blackhuhu.commandsystem.api.data;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;

/**
 * Java 表示。直接写入 Java 对象时保留非空原始引用，包括没有注册转换器的对象。
 * 实现类 {@code util.data_object.value.JavaValue<T>} 提供 {@code JavaValue(T value)} 构造器。
 * 原始对象的生命周期归调用方管理。原始引用不增加权限，不能用作授权范围。
 *
 * <p>原始可变对象的内部修改不触发断链。修改后必须重新 put，再使用其他表示。
 * 协议解码产生的可变 Java 数据按编解码契约隔离，不能经返回值修改缓存的快照。
 * 节点只存数据，不保存解码或复制用的编解码器及其闭包。
 */
public non-sealed interface JavaValue<T> extends Value {
    /** 原始引用保持身份。解码结果为交付用的副本，重新取数通过 {@link ValueContainer#toJava}。嵌套对象仍可按键更新。 */
    T value();
}
