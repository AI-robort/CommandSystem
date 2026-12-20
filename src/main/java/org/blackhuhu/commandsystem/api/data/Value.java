package org.blackhuhu.commandsystem.api.data;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;

/**
 * 同一字段已生成的表示由 {@link ValueContainer} 管理，组成双向环。单节点双向指向自身，两节点双向指向对方。
 * 节点类型不决定前后顺序。新表示转换成功后插入当前入口与其后继之间，并成为入口。
 * 命中已有表示时只把入口移到该节点，保留所有节点的相对顺序。
 * 直接查看邻居不触发转换，也不移动入口。遍历时用 == 判断是否回到起点。
 *
 * <p>同一协议类型、格式版本及兼容的转换环境中，Java、Lua 和二进制各至多一个节点。
 * 原始 Java 引用没有指定协议时，只按注册的确切类尝试自动转换。
 * 链接和当前表示均不参与业务相等性、哈希或序列化。转换不等于业务写入。
 */
public sealed interface Value permits JavaValue, LuaValue, ByteValue {
    /** 返回环中此节点的直接后继。 */
    Value forward();

    /** 返回环中此节点的直接前驱。 */
    Value backward();

    /** 此节点的协议类型和格式版本。没有指定协议的原始 Java 引用返回 null。 */
    DataType type();

    /** 仅协议的显式空值返回 true。缺少字段和没有协议均不代表显式空值。 */
    boolean isNull();
}
