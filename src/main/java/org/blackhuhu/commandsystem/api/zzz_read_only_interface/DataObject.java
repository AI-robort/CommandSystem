package org.blackhuhu.commandsystem.api.zzz_read_only_interface;

import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;

import java.util.Map;
import java.util.Optional;

/** 按键保存数据。构造、写入及取得容器均不调用编解码器。键按原名匹配。 */
public interface DataObject {
    /**
     * 写入 Value、ValueContainer 或普通 Java 引用。替换字段时脱离旧环，旧容器不会跟随新值。
     * 两个协议子对象按传入的键递归更新，未提到的子键保持不变。列表及标量整体替换。
     * 键为空、值为 Java null 或递归输入有环时抛出 IllegalArgumentException。
     */
    void put(String key, Object value);

    /** 按同一规则批量写入，先校验整批输入。普通对象保持原始引用。 */
    void put(Map<String, ?> values);

    /** 返回当前字段容器，缺少该键时返回 empty。 */
    Optional<ValueContainer> get(String key);

    /** 返回有序的只读映射副本，保留容器引用。 */
    Map<String, ValueContainer> values();

    /** 派生独立的字段表并替换或增加指定字段。 */
    DataObject with(String key, Value value);

    /** 派生字段表并保存 Java 原始引用。 */
    DataObject withLocal(String key, Object reference);

    /** 派生字段表并移除指定字段。 */
    DataObject without(String key);

    DataObject copy();
}
