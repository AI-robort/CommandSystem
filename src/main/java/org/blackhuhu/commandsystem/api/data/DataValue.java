package org.blackhuhu.commandsystem.api.data;

/**
 * 可传输字段。同类型写入保留字段身份及协议类型。结构化对象按传入的键递归写入，
 * 列表与标量整体替换内容。字段不持有注册表，不自行编解码。
 * 业务类型通过注册编解码器扩展。由调用方将字段交给
 * {@link org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec} 转换。
 */
public non-sealed interface DataValue extends Value {
    /** 完整的类型键和格式版本。读取类型不转换内容。 */
    DataType type();
}
