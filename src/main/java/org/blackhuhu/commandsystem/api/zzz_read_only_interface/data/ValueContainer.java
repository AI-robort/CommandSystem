package org.blackhuhu.commandsystem.api.zzz_read_only_interface.data;

import org.blackhuhu.commandsystem.api.data.Value;

/**
 * 保存一个字段的表示环。命中时只移动入口，缺少时才查共享注册表。
 * 缺少所需的转换器时返回 Java null。已注册的转换器执行失败时抛出 IllegalArgumentException。
 * 两种情况都不改变入口，也不添加节点。
 */
public interface ValueContainer {
    /** 查看当前节点，不转换。 */
    Value current();

    /** 原始 Java 值按引用返回。显式空值或 Java 类型不符时抛出 IllegalArgumentException。 */
    <T> T toJava(Class<T> expectedType);

    /** 返回隔离的 Cobalt 数据。协议空值对应 nil。组装 Lua 表时省略不支持转换的字段，保留其他元素的下标。 */
    org.squiddev.cobalt.LuaValue toLua();

    /** 返回不含类型头的字节副本。未知类型的已有字节仍可读取。 */
    byte[] toBytes();
}
