package org.blackhuhu.commandsystem.api.data.codec;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.DataValue;

import java.util.Optional;

/**
 * 每个逻辑端独立发布的转换表，按完整 {@link DataType} 登记 Java 值与二进制之间的转换。
 * 重复登记、类型冲突或非法格式版本抛出 {@link IllegalArgumentException}。
 *
 * <p>请求目标表示时优先复用同版结果，缺少结果时按需转换。
 * 中间容器也在成功后采用本次实际读取的戳。转换方法只在需要时解析和调用。
 * 找不到路径、类型冲突或内容损坏时抛出 {@link IllegalArgumentException}，
 * 报告源类型和目标形态。经过对象或列表时补充字段路径和元素位置。
 */
public interface DataCodecRegistry {
    /** 登记 Java 与二进制的双向转换。 */
    void registerJava(DataType type, JavaDataCodec<?> codec);

    /** 指定该 Java 类的默认类型。不同默认类型冲突。 */
    void setJavaDefault(DataType type);

    /** 发布只读索引。发布前转换或发布后变更均抛出 IllegalStateException。 */
    void freeze();

    /** 是否可按该类型读写二进制，包括内置结构类型。 */
    boolean hasJava(DataType type);

    /**
     * 显式查询类型元数据，不构造转换器。优先使用确切类，多个候选需要明确的默认项。
     * 没有精确候选时，基础整数与浮点数分别规范化为 Long 和 Double，
     * DataObject、List 和字符串键 Map 按内置容器处理。无候选或存在歧义时返回 empty。
     */
    Optional<DataType> inferJavaType(Object value);

    /**
     * 保存本地 Java 值，不要求存在类型映射。同端已有字段可以复用，
     * 容器按 {@link DataObject.Builder#put(String, Object)} 规则处理。
     */
    DataValue fromJava(Object value);

    /** 保留指定类型和版本。输入与转换器的匹配在请求转换时校验。 */
    DataValue fromJava(DataType type, Object value);

    /** 从确切类型和私有字节副本开始。保留未知类型，按对象协议校验结构和长度。 */
    DataValue fromBytes(DataType type, byte[] bytes);

    /** 同版 Java 表示可直接读取。无匹配的目标类型时拒绝，不将本地对象强制序列化。 */
    <J> J toJava(DataValue value, Class<J> expectedType);
}
