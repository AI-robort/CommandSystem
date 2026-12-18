package org.blackhuhu.commandsystem.api;

import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;

import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;

/**
 * 可直接写入的有序键值表。所有键按原名匹配，区分大小写，点和反斜杠都是普通字符。
 * 每个键直接持有当前环的入口 Value。成功读取某种表示后，该节点成为入口。
 * 连续读取同一种表示时先检查入口。普通 get 和 values 不发起转换，也不改变环的顺序。
 * 容器不保存编解码器，也不查询注册表。写入不提交事务或通知监听者。
 * 读取结果不保证持续有效，收到桥的更新通知后重新取数。
 *
 * <p>实现提供空构造和字段表构造。构造时只复制映射。共享同一个环的键能看到入口切换。
 * 替换一个键不拆除旧环，其他键和外部引用仍能访问原数据。
 */
public interface DataObject {
    /**
     * 写入开始一个新环，不继承先前转换的缓存，即使类型相同或再次写入同一原始对象。
     * 原有键位置不变，新键追加到末尾。写入完成后，旧环上尚未完成的转换不能覆盖新数据。
     *
     * <p>新旧字段均为协议结构化对象时，在原有子对象上递归写入本次指定的键。
     * 重建被写入字段的环，未提到的子键保留数据与缓存。列表及标量整体替换。
     * 结构化对象与列表的转换必须反映当前子字段，不能直接复用过期的整包缓存。
     *
     * @throws IllegalArgumentException 键为 null 或空串、字段为 null 或递归输入有环
     */
    void put(String key, Value value);

    /**
     * 按输入顺序写入。已有 Value 按单键写入规则处理。其他非空 Java 对象包装成 JavaValue，
     * 保留原始引用，不调用编解码器。原始 Map、列表和 DataObject 不自动展开。
     * 预先校验并固定整批来源。输入为 null、键非法或重复、值为 null 或递归有环时拒绝整批。
     * 空 Map 不改变数据。
     */
    void put(Map<String, ?> values);

    /** 返回按插入顺序排列的只读映射，记录读取时每个键的当前节点。 */
    Map<String, Value> values();

    /** 取得当前节点，不转换。字段缺失时返回 empty。 */
    Optional<Value> get(String key);

    /**
     * 使用传入的编解码器取得 Java 数据。成功后该键直接指向命中的或新生成的 JavaValue。
     * @throws NoSuchElementException 字段不存在
     * @throws IllegalArgumentException 类型不符、显式空值、转换器缺失或转换失败
     */
    <T> T get(String key, DataObjectCodec codec, Class<T> expectedType);

    /** 派生另一份数据并替换或追加该字段。原对象不变，已有键保留原位置。 */
    DataObject with(String key, Value value);

    /** 派生另一份数据，以 JavaValue 保存原始引用。已登记的类型可以写入网络和存档。 */
    DataObject withLocal(String key, Object reference);

    /** 派生另一份数据，移除指定字段。原对象不变。 */
    DataObject without(String key);
}
