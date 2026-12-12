package org.blackhuhu.commandsystem.api.data.codec;

import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.DataValue;

import java.util.Optional;

/**
 * 每个逻辑端独立装配的编解码注册表。按完整 DataType 查找，禁止隐式降级。
 * 自动推断只用于本地 Java 写入，读取和跨端传输始终使用值携带的确切类型版本。
 * 发布后允许并发查找。已注册的转换器收到非法内容时抛出 IllegalArgumentException，
 * 不得把解码失败当成未注册。
 */
public interface DataCodecRegistry {
    /** 登记 Java 转换。重复的类型与版本组合抛出 IllegalArgumentException。 */
    void registerJava(DataType type, JavaDataCodec<?> codec);

    /** 选择已登记的类型作为其 Java 类的默认表示。相同类的不同默认项发生冲突时拒绝发布。 */
    void setJavaDefault(DataType type);

    /** 完成注册并发布只读索引。发布前转换或发布后变更均抛出 IllegalStateException。 */
    void freeze();

    boolean hasJava(DataType type);

    /**
     * 推断默认类型。按实际类精确查找，单一候选直接使用，多个候选需要明确的默认项。
     * 没有精确候选时，基础整数与浮点数分别规范化为 Long 和 Double，
     * DataObject、List 和字符串键 Map 按内置容器处理。禁止按注册顺序猜测。
     * 无候选或存在歧义时返回 empty，调用方可改用显式类型。
     */
    Optional<DataType> inferJavaType(Object value);

    /**
     * 自动写入。已有 DataValue 直接复用，容器递归处理。缺少唯一类型或非法输入时
     * 抛出 IllegalArgumentException，错误应指出具体字段路径或元素位置。
     */
    DataValue fromJava(Object value);

    /** 显式指定类型并取得独立快照。无匹配 Java 转换器或输入类型不符时抛出 IllegalArgumentException。 */
    DataValue fromJava(DataType type, Object value);

    /** 优先读取匹配的 Java 快照。无匹配 Java 转换器或目标类型不符时抛出 IllegalArgumentException。 */
    <J> J toJava(DataValue value, Class<J> expectedType);
}
