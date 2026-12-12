package org.blackhuhu.commandsystem.api.data.codec;

/**
 * 一种类型和版本的 Java 编解码器，允许单独注册。
 * 实现可并发调用，不得保留调用方的可变数据或跨请求共享可变临时状态。
 * 同一版本应稳定编码同一内容。普通转换器在写入时编码并复制字节，
 * 每次读取可变对象时从独立字节解码。能可靠隔离对象时可实现 Snapshotting。
 * 不支持的输入、截断、尾随字节及超限内容以 IllegalArgumentException 拒绝。
 */
public interface JavaDataCodec<J> {
    /** 用于校验 Java 输入和目标类型。由数据类型键选择编解码器。 */
    Class<J> javaType();

    byte[] encodeJava(J value);

    J decodeJava(byte[] bytes);

    /**
     * 可选的快照能力。写入时先隔离 Java 输入，首次请求字节时才编码。
     * 从网络字节首次读取 Java 值时可缓存隔离后的结果。缓存只属于该值与本转换器，
     * 不跨逻辑端或不同转换器实例复用。不得依赖已关闭的世界、线程或会话。
     */
    interface Snapshotting<J> extends JavaDataCodec<J> {
        /**
         * 写入快照和向调用方交付 Java 值时均调用。深度不可变的值可以返回自身。
         * 可变值必须复制所有可变子对象，调用方修改副本不得改变原内容或已编码的字节。
         */
        J copy(J value);
    }
}
