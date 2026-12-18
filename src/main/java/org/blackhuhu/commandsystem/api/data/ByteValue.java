package org.blackhuhu.commandsystem.api.data;

/**
 * 二进制表示。协议类型和格式版本由 {@link Value#type()} 提供。
 * 即使本端没有对应的转换器，也可保留并转发未知协议的原始内容。
 */
public non-sealed interface ByteValue extends Value {
    /** 取得不含类型头的独立字节副本，修改副本不影响缓存。 */
    byte[] value();
}
