package org.blackhuhu.commandsystem.api.data;

import org.blackhuhu.commandsystem.api.DataObject;

/**
 * 当前逻辑端内传递的原始 Java 引用，例如 Ref、函数或执行器。通过
 * {@link DataObject.Builder#putLocal} 或 {@link DataObject#withLocal} 显式写入。
 * 即使该 Java 类型有编解码器，整个字段也不进入二进制、JSON、NBT、跨端差量或 Lua 数据快照。
 *
 * <p>字段按引用身份比较，持有方自行协调线程访问和资源释放。快照固定引用身份，
 * 所指对象的内部变化不会更新快照、触发置脏或随桥事务回滚。不得借此绕过写桥修改受管数据。
 * 持有引用不赋予额外权限，也不延长原会话、句柄或 Ref 的有效期。
 *
 * @param <T> 原始 Java 对象的类型
 */
public non-sealed interface LocalValue<T> extends Value {
    /** 返回写入时的同一个非空实例，不复制、不转换。 */
    T value();
}
