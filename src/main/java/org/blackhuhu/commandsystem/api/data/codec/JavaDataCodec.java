package org.blackhuhu.commandsystem.api.data.codec;

/**
 * 一种类型和版本的 Java 编解码器，允许单独注册。
 * 同一实现可由多个逻辑端并发调用，不得保留调用方的可变数据或跨请求共享可变临时状态。
 * 同一版本应稳定编码同一内容。仅在二进制与 Java 之间实际转换时调用。
 * 写出匹配 {@link RegisterDataCodec#javaType()} 的原始 Java 引用时，编码器接收本次读取的原始引用。
 * 不得修改或保留原始业务引用。读取本地 Java 值本身不经过本接口。
 * 不支持的输入、截断、尾随字节及超限内容以 IllegalArgumentException 拒绝。
 */
public interface JavaDataCodec<J> {
    /** 用于校验 Java 输入和目标类型。由数据类型键选择编解码器。 */
    Class<J> javaType();

    byte[] encodeJava(J value);

    J decodeJava(byte[] bytes);

    /**
     * 可选的复制能力。转换边界需要独立副本时使用。
     * 不跨逻辑端或不同转换器实例复用可变结果。不得依赖已关闭的世界、线程或会话。
     */
    interface Snapshotting<J> extends JavaDataCodec<J> {
        /**
         * 复制转换结果时调用。深度不可变的值可以返回自身。
         * 可变值必须复制所有可变子对象，调用方修改副本不得改变原内容或已编码的字节。
         */
        J copy(J value);
    }
}
