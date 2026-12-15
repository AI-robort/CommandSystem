package org.blackhuhu.commandsystem.api.data.codec;

/**
 * 一种类型和版本的 Java 编解码器，允许单独注册。
 * 实现可并发调用，不得保留调用方的可变数据或跨请求共享可变临时状态。
 * 同一版本应稳定编码同一内容。仅在二进制与 Java 之间实际转换时调用。
 * 本地写入不要求提供本接口，也不以编码代替复制。Lua 转换独立注册 {@link LuaDataCodec}。
 * 不支持的输入、截断、尾随字节及超限内容以 IllegalArgumentException 拒绝。
 */
public interface JavaDataCodec<J> {
    /** 用于校验 Java 输入和目标类型。由数据类型键选择编解码器。 */
    Class<J> javaType();

    byte[] encodeJava(J value);

    J decodeJava(byte[] bytes);

    /**
     * 可选的复制能力。转换边界需要独立副本时使用。不会为本地存入引用提前构造转换器。
     * 从二进制首次读取 Java 值时可缓存隔离后的结果。缓存只属于该值与本转换器，
     * 不跨逻辑端或不同转换器实例复用。不得依赖已关闭的世界、线程或会话。
     */
    interface Snapshotting<J> extends JavaDataCodec<J> {
        /**
         * 复制转换结果时调用。深度不可变的值可以返回自身。
         * 可变值必须复制所有可变子对象，调用方修改副本不得改变原内容或已编码的字节。
         */
        J copy(J value);
    }
}
