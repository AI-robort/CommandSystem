package org.blackhuhu.commandsystem.api.data.codec;

import org.squiddev.cobalt.LuaValue;

/**
 * 一个数据类型和格式版本的 Java 与 Cobalt 双向转换。可独立于 {@link JavaDataCodec} 注册。
 * 转换器只接收普通数据，不读取全局环境，不创建 LuaState，不缓存 Ref、线程或调用帧。
 * 不同 Ref 可以并发调用同一转换器。不得改写输入或在调用间共享可变结果。
 *
 * <p>只允许能独立保存的值。拒绝函数、线程、userdata、环表及超限内容。
 * 数值范围、精度或表结构不受支持时抛出 {@link IllegalArgumentException}，
 * 不将失败静默转换为 nil。显式空值由宿主处理。
 */
public interface LuaDataCodec<T> {
    /** 与同一类型、版本的二进制转换器使用同一 Java 类型。 */
    Class<T> javaType();

    /** 生成不依赖调用帧的 Lua 数据。不得返回 Java null。 */
    LuaValue toLua(T value);

    /** 还原该格式声明的 Java 值。不得返回 Java null。 */
    T fromLua(LuaValue value);
}
