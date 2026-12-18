package org.blackhuhu.commandsystem.api.data.codec;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.LocalValue;
import org.squiddev.cobalt.LuaValue;

import java.util.Optional;

/**
 * 每个逻辑端独立发布的转换表。按完整 {@link DataType} 分别登记 Java 与二进制、Lua 与二进制
 * 的双向转换。两组可独立存在。禁止为 {@link LocalValue} 登记转换器。
 * 同组重复登记、类型冲突或非法格式版本抛出 {@link IllegalArgumentException}。
 *
 * <p>请求目标表示时优先复用同版结果，缺少结果时按需转换。
 * 转换成功后才缓存对应表示。转换方法只在需要时解析和调用。
 * 找不到路径、类型冲突或内容损坏时抛出 {@link IllegalArgumentException}，
 * 报告源类型和目标形态。经过对象或列表时补充字段路径和元素位置。
 */
public interface DataCodecRegistry {
    /** 登记 Java 与二进制的双向转换。 */
    void registerJava(DataType type, JavaDataCodec<?> codec);

    /** 登记 Lua 快照与二进制的双向转换。 */
    void registerLua(DataType type, LuaDataCodec codec);

    /** 指定该 Java 类的默认类型。不同默认类型冲突。 */
    void setJavaDefault(DataType type);

    /** 发布只读索引。发布前转换或发布后变更均抛出 IllegalStateException。 */
    void freeze();

    /** 是否可按该类型读写二进制，包括内置结构类型。 */
    boolean hasJava(DataType type);

    /** 本端能否按该类型在 Lua 快照与二进制之间转换。 */
    boolean hasLua(DataType type);

    /**
     * 显式查询类型元数据，不构造转换器。优先使用确切类，多个候选需要明确的默认项。
     * 没有精确候选时，基础整数与浮点数分别规范化为 Long 和 Double，
     * DataObject、List 和字符串键 Map 按内置容器处理。无候选或存在歧义时返回 empty。
     */
    Optional<DataType> inferJavaType(Object value);

    /**
     * 同端 DataValue 可复用，容器按 {@link DataObject.Builder#put(String, Object)} 规则处理。
     * 普通 Java 值按推断类型编码为二进制快照。无匹配类型或无法确定唯一类型时拒绝，
     * 需要传原始引用时使用 {@link DataObject.Builder#putLocal}。
     */
    DataValue fromJava(Object value);

    /** 使用指定协议类型和版本写入 Java 数据。拒绝 LocalValue 或与类型不符的输入。 */
    DataValue fromJava(DataType type, Object value);

    /** 从确切类型和私有字节副本开始。保留未知类型，按对象协议校验结构和长度。 */
    DataValue fromBytes(DataType type, byte[] bytes);

    /**
     * 在本端 Ref 的安全执行范围内保存独立的 Lua 数据，普通表按值隔离，按需生成二进制。
     * @throws IllegalArgumentException 类型冲突、超限、循环引用或含函数、线程、userdata 等运行时值
     */
    DataValue fromLua(DataType type, LuaValue value);

    /** 读取指定 Java 类型。普通值从二进制解码，结构化容器保留字段关系。 */
    <J> J toJava(DataValue value, Class<J> expectedType);

    /** 读取 Lua 数据。可变表按副本交付，嵌套对象的本地字段一并排除，不创建新 Lua 核心。 */
    LuaValue toLua(DataValue value);
}
