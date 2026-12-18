package org.blackhuhu.commandsystem.api;

import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;

import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;

/**
 * 可直接写入的有序键值表。所有键按原名匹配，区分大小写，点和反斜杠都是普通字符。
 * 普通存取只处理原始字段。需要 Java 值时，由调用方在读取时传入编解码器。
 * 容器不持有编解码器，不查询注册表。写入只改变当前数据，不提交数据库事务或发出通知。
 * 已持有的数据不保证持续有效。需要最新结果时，由读取桥通知调用方重新取数。
 *
 * <p>实现类 {@code org.blackhuhu.commandsystem.util.data_object.DataObject} 只提供两个公开构造器。
 * {@code DataObject()} 创建空表。{@code DataObject(Map<String, ? extends Value> values)}
 * 按迭代顺序复制键与字段的映射。直接复用同一 Value 时，共享该字段的后续原地更新。
 * 字段表为 null、键为空或重复、键或字段为 null 时抛出 IllegalArgumentException。
 */
public interface DataObject {
    /**
     * 按键写入当前对象。键不存在或字段类型不同时，直接保存传入的 Value 实例。
     * 同类型时保留旧 Value 的身份，写入后更换该字段的戳。原有键位置不变，新键追加到末尾。
     *
     * <p>新旧字段都是相同协议类型的结构化 DataObject 时，沿用原来的子对象，在该对象上
     * 逐层按本规则写入传入的字段。只处理输入中出现的键，缺省键的映射、内容和戳保持不变。
     * 列表和标量仍整体替换内容，LocalValue 仍仅替换引用。显式空值是一次写入，不表示删除。
     * 每层直接写入的同类型字段各换一次戳。单独修改子对象时不向未写入的父级传播戳。
     *
     * <p>两个 DataValue 的类型键和格式版本相同时可原地更新。
     * 两个 LocalValue 引用相同运行时 Java 类时可原地更新。其余情况直接替换。
     * 已持有旧字段的调用方能看到原地更新。字段被替换后，须按键重新取得新实例。
     *
     * @throws IllegalArgumentException 键为 null、空串，value 为 null，或递归写入遇到循环引用
     */
    void put(String key, Value value);

    /**
     * 按输入 Map 的迭代顺序写入当前对象。已有 {@link Value} 保留类别，沿用单字段 put 的规则。
     * 其他非空 Java 对象按原始引用存为 {@link org.blackhuhu.commandsystem.api.data.LocalValue}，
     * 包括数字、字符串、数组、Map、列表和直接传入的 DataObject。整个过程不调用编解码器。
     * 只有显式传入的结构化数据字段才递归写入。普通 Map 作为单个字段值时保留同一实例。
     * 先校验整批并取得待写入内容，再执行写入。空表无操作。
     * @throws IllegalArgumentException 输入为 null、键名非法或重复、值为 null 或递归遇到环，整批不写入
     */
    void put(Map<String, ?> values);

    /** 返回本次读取的只读映射，保留插入顺序。映射中的 Value 仍是实际字段引用。 */
    Map<String, Value> values();

    /** 取得原始字段。缺失时返回 empty，显式空值仍是一个字段。 */
    Optional<Value> get(String key);

    /**
     * 按原始键取出字段，交给本次传入的 {@link DataObjectCodec#toJava}，直接返回指定类型的结果。
     * 容器不保存编解码器或解码结果。读取本地字段时只核对类型，返回原始引用。
     *
     * @param key 字段原名
     * @param codec 本次读取使用的编解码器
     * @param expectedType 期望的 Java 类型，数值使用包装类型
     * @param <T> 返回值的类型
     * @return 编解码器返回的 Java 值
     * @throws NoSuchElementException 字段缺失，此时不调用编解码器
     * @throws IllegalArgumentException 字段为显式空值、类型不匹配、缺少转换器或内容损坏
     */
    <T> T get(String key, DataObjectCodec codec, Class<T> expectedType);

    /** 派生另一份数据并替换或追加该字段。原对象不变，已有键保留原位置。 */
    DataObject with(String key, Value value);

    /** 派生另一份数据，保存同端 Java 对象的非空原始引用。 */
    DataObject withLocal(String key, Object reference);

    /** 派生另一份数据，移除指定字段。原对象不变。 */
    DataObject without(String key);
}
