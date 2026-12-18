package org.blackhuhu.commandsystem.api.data.codec;

import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.Value;

import java.util.Optional;

/**
 * 编解码器的注册表。按完整 {@link DataType} 分别登记 Java、Lua 对应的转换器及默认类型。
 * 同组重复登记、类型冲突、格式版本非法或尝试为 {@link Value} 包装类登记转换器时抛出
 * IllegalArgumentException。冻结后仅供查询，实际转换由 {@link DataObjectCodec} 发起。
 * 注册表不持有对象编解码器，也不按逻辑端重复装配。
 */
public interface DataCodecRegistry {
    /** 登记 Java 与二进制的双向转换。 */
    void registerJava(DataType type, JavaDataCodec<?> codec);

    /** 登记 Lua 快照与二进制的双向转换。 */
    void registerLua(DataType type, LuaDataCodec codec);

    /** 指定该 Java 类的默认类型，同时允许按确切类自动写出原始 Java 引用。不同默认类型冲突。 */
    void setJavaDefault(DataType type);

    /** 发布只读索引。发布前查询或发布后变更均抛出 IllegalStateException。 */
    void freeze();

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
