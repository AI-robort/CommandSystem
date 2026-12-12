package org.blackhuhu.commandsystem.api.data.codec;

import com.mojang.serialization.Codec;
import org.blackhuhu.commandsystem.api.DataObject;

import java.util.Map;

/**
 * 对象级协议。实例绑定读写限额与本端已发布的类型索引，可跨线程使用。
 * 对象格式版本、快照修订标识、字段类型版本彼此独立。协议读写保留未知字段的原始字节。
 * 写出延迟值时可能调用其 Java 编码器。解包不调用业务类型的解码器。
 */
public interface DataObjectCodec {
    /**
     * 最大对象字节数、单对象字段数、单键 UTF-8 字节数、单值字节数、嵌套深度、
     * 整棵数据树的字段与列表元素总数，均为正数。递归展开容器时继承剩余额度，
     * 延迟读取子对象也不得通过重置额度绕过限制。
     */
    record Limits(int objectBytes, int fields, int keyBytes, int valueBytes, int depth, int elements) {}

    Limits limits();

    /** 创建使用当前 Java 类型索引的独立构建器。 */
    DataObject.Builder builder();

    /**
     * 直接将 Map 的条目作为顶层字段，键原样保留，等价于 {@code builder().putAll(fields).build()}。
     * 递归转换嵌套 Map 和 List，复用已有 DataValue，生成带独立修订标识的新快照。
     * @see DataObject.Builder#putAll(Map)
     */
    DataObject fromMap(Map<String, ?> fields);

    /**
     * 将扁平的路径表构建成嵌套快照，等价于 {@code builder().putPaths(fields).build()}。
     * @see DataObject.Builder#putPaths(Map)
     */
    DataObject fromPaths(Map<String, ?> fields);

    /** 当前写出的对象协议版本。读取不支持的版本必须明确失败。 */
    int formatVersion();

    /**
     * JSON 与 NBT 共用的 Mojang Codec，分别配合 JsonOps 和 NbtOps。
     * 使用带类型与版本的无损格式，保留顺序、修订标识、未知字节、显式空值及大整数。
     * 与二进制入口使用相同的结构限制，读取失败通过 DataResult 返回错误。
     */
    Codec<DataObject> structured();

    /** 按顺序写入对象协议版本、修订标识、字段数及各字段的键、类型、版本、长度和原始字节。 */
    byte[] encode(DataObject object);

    /**
     * 恢复独立的不可变快照。分配内存前检查长度与剩余字节，防止加法溢出。
     * 未注册的字段类型仍保留类型标识和原始字节。业务入口另行校验允许的字段及类型。
     * 两个方向均拒绝超限、重复字段及非法类型标识。解码还应拒绝未知对象格式、
     * 非法 UTF-8、截断和多余字节。失败抛出 IllegalArgumentException，不返回部分对象。
     */
    DataObject decode(byte[] bytes);
}
