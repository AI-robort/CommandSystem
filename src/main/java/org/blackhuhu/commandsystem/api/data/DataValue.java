package org.blackhuhu.commandsystem.api.data;

/**
 * 单个不可变数据值。协议只包含类型标识和该版本的二进制内容。
 *
 * <p>本地允许从已隔离的 Java 快照或私有字节开始。仅在需要时生成另一种表示，
 * 并以线程安全的方式缓存成功结果。不能保留调用方的数组。
 * 查询类型和空值状态不会触发编码。缓存状态不影响内容相等性。
 */
public interface DataValue {
    DataType type();

    /** 显式空值与字段缺失不同。 */
    boolean isNull();

    /** 必要时先编码，返回独立副本，不包含类型头。编码失败不得发布半成品。 */
    byte[] bytes();
}
