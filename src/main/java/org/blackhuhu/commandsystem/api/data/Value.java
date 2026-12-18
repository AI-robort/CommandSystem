package org.blackhuhu.commandsystem.api.data;

import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

/**
 * DataObject 的一个字段。DataValue 参与数据交换，LocalValue 只在所属逻辑端保留原引用。
 * 字段写入时确定类别，替换整个字段才能改变类别。编解码器的有无不改变字段类别。
 */
public sealed interface Value permits DataValue, LocalValue {
    /** 本端字段的固定戳。共享该字段的快照读取同一个戳。 */
    Stamp stamp();

    /** 只有表示显式空值的 DataValue 返回 true。字段缺失由 DataObject.get 返回空表示。 */
    boolean isNull();
}
