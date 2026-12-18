package org.blackhuhu.commandsystem.api.data;

import org.blackhuhu.commandsystem.api.DataObject;

/**
 * 同端 Java 引用，按引用身份比较。实现类 {@code org.blackhuhu.commandsystem.util.data_object.LocalValue}
 * 公开构造器 {@code LocalValue(T reference)}，接收非空引用，供调用方直接传给 {@link DataObject#put(String, Value)}。
 * 同类写入替换字段持有的引用，先前取得的 Java 对象本身不会被改写。
 * 持有方负责线程访问和资源释放。持有引用不增加权限，也不延长会话、句柄或 Ref 的有效期。
 * 引用对象的内部变化不参与快照历史和事务回滚，不能用作授权范围。
 *
 * @param <T> 原始 Java 对象的类型
 */
public non-sealed interface LocalValue<T> extends Value {
    /** 返回当前保存的非空原始实例，不复制、不解码。 */
    T value();
}
