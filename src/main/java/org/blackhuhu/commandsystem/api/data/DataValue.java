package org.blackhuhu.commandsystem.api.data;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.util.Optional;

/**
 * 可传输的只读字段。类型和数据在创建后固定，多个 {@link DataObject} 可安全共享同一个字段。
 * 使用 {@link DataCodecRegistry#fromJava(Object)}、{@link DataCodecRegistry#fromLua} 或
 * {@link DataCodecRegistry#fromBytes} 创建新字段，再通过 {@link DataObject#with(String, Object)}
 * 构造新快照。构造快照不会写回数据库。
 *
 * <p>Lua 和二进制表示按需转换，转换结果可缓存。只发布成功结果，失败时允许重试。
 * 并发读取及缓存填充不得改变数据、字段戳或所属快照的修订标识。
 * 可变 Java 数据、Lua 表和字节数组以独立副本交付。嵌套对象和列表保持只读，
 * 转成 Lua 或二进制时递归排除 {@link LocalValue}。
 */
public non-sealed interface DataValue extends Value {
    /** 同一字段的两个容器。 */
    enum Form { LUA, BINARY }

    /** 已生成的表示返回本字段的固定戳，尚未生成时为空。查询不触发转换。 */
    Optional<Stamp> snapshotStamp(Form form);

    /** 完整协议类型与格式版本。未知类型的原始二进制仍然可以转发。 */
    DataType type();

    /**
     * 按需取得当前版本的二进制内容，返回独立副本，不含类型头。
     * 读取 Java 和 Lua 数据分别见 {@link DataCodecRegistry#toJava} 和 {@link DataCodecRegistry#toLua}。
     * @throws IllegalArgumentException 无转换路径、编码失败或内容超限
     */
    byte[] bytes();
}
