package org.blackhuhu.commandsystem.api.data.codec;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;

import java.util.List;
import java.util.Optional;

/**
 * 编解码器的注册表。按完整 {@link DataType} 分别登记 Java、Lua 对应的转换器及默认类型。
 * 同组重复登记、类型冲突、格式版本非法或尝试为 {@link Value} 包装类登记转换器时抛出
 * IllegalArgumentException。冻结后仅供查询，字段转换由 {@link ValueContainer} 按需发起。
 * 同一进程共享登记结果。转换器在首次实际使用时创建。
 */
public interface DataCodecRegistry {
    /** 对象和列表分别注册。整树共享同一次读写的限额，编码时跳过未注册的原始字段，列表保持下标。
     * 普通 Java 标量仍用 JavaDataCodec。格式 1 的字节布局不变，输入非法或超限时抛出 IllegalArgumentException。
     */
    interface Binary<T> {
        byte[] encode(T value, DataCodecRegistry registry);
        T decode(byte[] bytes, DataCodecRegistry registry);
    }

    /** 独立工具可以使用更小的读写限额。 */
    record Limits(int objectBytes, int fields, int keyBytes, int valueBytes, int depth, int elements) {}

    Limits limits();

    /** 查询胜出的对象编解码器，首次使用才构造。 */
    Binary<DataObject> objectCodec();

    /** 查询胜出的列表编解码器，首次使用才构造。 */
    Binary<List<ValueContainer>> listCodec();

    /** 登记 Java 与二进制的双向转换。 */
    void registerJava(DataType type, JavaDataCodec<?> codec);

    /** 登记 Lua 快照与二进制的双向转换。 */
    void registerLua(DataType type, LuaDataCodec codec);

    /** 指定该 Java 类的默认类型，同时允许按确切类自动写出原始 Java 引用。不同默认类型冲突。 */
    void setJavaDefault(DataType type);

    /** 发布只读索引。发布前查询或发布后变更均抛出 IllegalStateException。 */
    void freeze();

    /**
     * 查询原始 Java 引用的自动写出类型，只读元数据，不构造转换器。
     * 没有自动写出声明时返回 null，不隐式展开普通 Map 或 List。
     */
    DataType automaticType(Object reference);

    /** 取得胜出的 Java 标量编解码器，首次使用才构造。未登记时抛出 IllegalArgumentException。 */
    JavaDataCodec<?> javaCodec(DataType type);

    /** 取得胜出的 Lua 标量编解码器，首次使用才构造。未登记时抛出 IllegalArgumentException。 */
    LuaDataCodec luaCodec(DataType type);

    /** 是否可按该类型读写二进制，包括内置结构类型。 */
    boolean hasJava(DataType type);

    /** 能否按该类型在 Lua 快照与二进制之间转换。 */
    boolean hasLua(DataType type);

    /**
     * 查询类型元数据，不构造转换器。下述普通 Java 推断不用于原始 JavaValue 的自动写出。优先使用确切类，多个候选需要明确的默认项。
     * 没有精确候选时，基础整数与浮点数分别规范化为 Long 和 Double，
     * DataObject、List 和字符串键 Map 按内置容器处理。无候选或存在歧义时返回 empty。
     */
    Optional<DataType> inferJavaType(Object value);
}
