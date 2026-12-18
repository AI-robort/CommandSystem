package org.blackhuhu.commandsystem.api.data.codec;

import com.mojang.serialization.Codec;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.LocalValue;
import org.blackhuhu.commandsystem.api.data.Value;
import org.squiddev.cobalt.LuaValue;

import java.util.Map;

/**
 * 调用方显式使用的编解码入口。按类型键和格式版本自动查找注册的转换器。
 * 客户端和服务端使用同一协议，同一游戏进程共享只读注册表和线程安全的编解码器。
 * 编解码器不持有世界、会话、连接或 LuaState。独立工具可以使用单独配置。
 *
 * <p>输入类型不符、缺少所需转换器、结构成环、超限或内容损坏时抛出
 * IllegalArgumentException。未知协议类型可保留并转发原始字节。
 * 网络、存档及 Lua 表转换递归跳过 {@link LocalValue} 的键和值，列表元素保持原下标。
 */
public interface DataObjectCodec {
    /** 全部限额为正，嵌套数据共用同一份深度和元素预算。 */
    record Limits(int objectBytes, int fields, int keyBytes, int valueBytes, int depth, int elements) {}

    Limits limits();

    /** 根据注册表推断类型并保存独立数据。Java null 表示显式空值，原始引用用 LocalValue 保存。 */
    DataValue fromJava(Object value);

    /** 指定协议类型和格式版本，校验 Java 输入并编码。 */
    DataValue fromJava(DataType type, Object value);

    /** 在所属 Ref 的安全执行范围内隔离 Lua 数据。拒绝函数、线程、userdata 和循环表。 */
    DataValue fromLua(DataType type, LuaValue value);

    /** 复制不含类型头的字节，校验结构类型和长度，保留未知类型原文。 */
    DataValue fromBytes(DataType type, byte[] bytes);

    /**
     * 把普通 Java 数据批量转换为字段表。按 Map 顺序处理原始键，保留已有字段的类别。
     * 递归复制字符串键 Map、List 和字节数组。容器内 null 为显式空值。
     * 列表拒绝直接的 LocalValue 元素，列表中的子对象可保存本地字段。
     */
    DataObject fromMap(Map<String, ?> fields);

    /**
     * 把取出的字段转换为指定 Java 类型。可变 Java 数据以独立副本交付。嵌套对象可按键写入，列表结构只读。
     * 显式空值不能转换为 Java 对象。LocalValue 仅检查类型并交还同一引用，不调用转换器。
     */
    <J> J toJava(Value field, Class<J> expectedType);

    /** 将数据字段转换成独立的 Lua 值。拒绝直接传入本地引用，不创建 Lua 核心。 */
    LuaValue toLua(Value field);

    /** 取得数据字段的独立字节副本，不含类型头。拒绝直接传入本地引用。 */
    byte[] toBytes(Value field);

    /** 整体对象的协议格式版本，与各字段的类型版本独立。 */
    int formatVersion();

    /** 按原顺序写出完整快照。先过滤本地字段再计数，转换失败不交付部分结果。 */
    byte[] encode(DataObject object);

    /**
     * 读取完整快照，只解析协议结构，不调用业务类型解码器。按需转换由调用方另行发起。
     * 分配前校验长度和剩余字节。拒绝未知对象格式、非法类型、重复键、非法 UTF-8、截断或多余字节。
     */
    DataObject decode(byte[] bytes);

    /** JSON 与 NBT 共用完整快照的过滤和限额规则，失败通过 DataResult 返回。 */
    Codec<DataObject> structured();
}
