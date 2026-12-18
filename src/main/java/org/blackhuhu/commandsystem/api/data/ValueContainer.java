package org.blackhuhu.commandsystem.api.data;

/** 保存一个字段的表示环。命中时只移动入口，缺少时才查共享注册表。转换失败不改变入口。 */
public interface ValueContainer {
    /** 查看当前节点，不转换。 */
    Value current();

    /** 原始 Java 值按引用返回，显式空值、类型不符或缺少转换器时抛出 IllegalArgumentException。 */
    <T> T toJava(Class<T> expectedType);

    /** 返回隔离的 Cobalt 数据。协议空值对应 nil。 */
    org.squiddev.cobalt.LuaValue toLua();

    /** 返回不含类型头的字节副本。未登记的原始引用无法直接转换。 */
    byte[] toBytes();
}
