package org.blackhuhu.commandsystem.api.data;

import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

/**
 * DataObject 保存的字段。DataValue 保存可交换数据，LocalValue 保存同端引用。
 * 由 DataObject.put 统一写入。复用同一个字段实例的键会共同看到其原地更新。
 */
public sealed interface Value permits DataValue, LocalValue {
    /**
     * 当前字段内容的不可变戳。原地写入时内容和新戳一起发布，已取得的旧戳保持不变。
     * 直接替换时沿用传入字段的戳。读取、编解码均不换戳。戳不参与内容比较、序列化或监听。
     */
    Stamp stamp();

    /** 仅表示显式空值的 DataValue 返回 true。字段缺失由 get 返回 empty。 */
    boolean isNull();
}
