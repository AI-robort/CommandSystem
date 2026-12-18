package org.blackhuhu.commandsystem.api.data.codec;

import com.mojang.serialization.Codec;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.ByteValue;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.LuaValue;
import org.blackhuhu.commandsystem.api.data.Value;

import java.util.Map;

/**
 * 调用方显式使用的编解码入口。按类型键和格式版本自动查找注册的转换器。
 * 客户端和服务端使用同一协议，同一游戏进程共享只读注册表和线程安全的编解码器。
 * 编解码器不持有世界、会话、连接或 LuaState。独立工具可以使用单独配置。
 *
 * <p>输入类型不符、缺少所需转换器、结构成环、超限或内容损坏时抛出
 * IllegalArgumentException。未知协议类型可保留并转发原始字节。
 *
 * <p>先检查环的当前入口。若类型不符，沿环按节点身份查找，最多一圈。
 * 命中时复用节点并移动入口，不重新排列邻居。未命中时才尝试转换。
 * 转换成功后在当前入口之后插入新节点，并将入口移到新节点。
 * Java 和 Lua 的中转字节仅在请求二进制表示时才作为 ByteValue 加入环。
 * DataObject 持有最近一次成功选中的节点。节点不需要反向持有 DataObject、键或会话。
 * 失败时不切换该字段，已被 put 替换的环不能重新挂回。并发转换不得重复挂接同种表示。
 *
 * <p>缓存只可用于同一协议和兼容的编解码器。更换独立编解码器时，以原始表示重新转换，
 * 不沿用另一注册表的推断和解码结果。不可隔离的可变解码结果不跨调用复用。
 * 子对象允许独立写入，含可变子字段的容器须按当前子字段重新生成派生表示，
 * 仅复用仍有效的叶子转换，不叠加同种表示的历史节点。
 */
public interface DataObjectCodec {
    /** 全部限额为正，嵌套数据共用同一份深度和元素预算。 */
    record Limits(int objectBytes, int fields, int keyBytes, int valueBytes, int depth, int elements) {}

    Limits limits();

    /**
     * 按原协议推断并保存独立数据，Java null 表示显式空值。
     * 原始引用可直接构造 JavaValue 或用 DataObject.put(Map) 写入，写入时不做转换。
     */
    Value fromJava(Object value);

    /** 指定协议类型和格式版本并保存独立数据，保留既有的输入校验与可变对象隔离。 */
    Value fromJava(DataType type, Object value);

    /** 隔离 Lua 数据。拒绝函数、线程、userdata 和循环表。 */
    LuaValue fromLua(DataType type, org.squiddev.cobalt.LuaValue value);

    /** 复制不含类型头的字节，校验结构类型和长度，保留未知类型原文。 */
    ByteValue fromBytes(DataType type, byte[] bytes);

    /**
     * 显式导入 Java 数据，递归复制字符串键 Map、列表和字节数组。已有字段保留类别。
     * 列表下标固定，不接受未指定协议的原始引用作为直接元素。子对象中的字段按键处理。
     */
    DataObject fromMap(Map<String, ?> fields);

    /**
     * 成功后切换到对应的 JavaValue。原始引用只检查目标类型并交还同一对象。
     * 从快照解码的可变值对外隔离，嵌套对象可按键写入。显式空值不能转换为 Java 对象。
     */
    <J> J toJava(Value field, Class<J> expectedType);

    /** 成功后切换到 LuaValue，交付独立的 Cobalt 数据，不创建 Lua 核心。 */
    org.squiddev.cobalt.LuaValue toLua(Value field);

    /**
     * 成功后切换到 ByteValue。返回不含类型头的独立字节副本。
     * 未指定协议的 JavaValue 按 {@link RegisterDataCodec#javaType()} 精确匹配，
     * 直接转换未登记的引用时抛出 IllegalArgumentException。
     */
    byte[] toBytes(Value field);

    /** 整体对象格式版本与字段协议版本独立。 */
    int formatVersion();

    /**
     * 按原顺序递归写出。匹配的字段复用或生成 ByteValue，原表示保留在环上。
     * 未登记的 Java 引用跳过整个键值对，不猜测其容器或数字类型。
     * 只统计实际输出的字段，列表下标保持不变。转换错误或超限时不交付部分结果。
     */
    byte[] encode(DataObject object);

    /**
     * 读取完整快照，只解析协议结构，不调用业务类型解码器。按需转换由调用方另行发起。
     * 分配前校验长度和剩余字节。拒绝未知对象格式、非法类型、重复键、非法 UTF-8、截断或多余字节。
     */
    DataObject decode(byte[] bytes);

    /** JSON 与 NBT 共用完整快照的过滤和限额规则，失败通过 DataResult 返回。 */
    Codec<DataObject> structured();
}
