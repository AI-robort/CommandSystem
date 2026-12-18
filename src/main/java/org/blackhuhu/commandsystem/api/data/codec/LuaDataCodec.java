package org.blackhuhu.commandsystem.api.data.codec;

import org.squiddev.cobalt.LuaValue;

/**
 * 一种协议类型的 Lua 数据与二进制双向转换。与同一类型及格式版本的 JavaDataCodec
 * 共用字节格式。可由不同端的多个 Ref 并发调用，不创建或持有 LuaState，不保留 Ref、调用帧或可变输入。
 * 只接受能独立保存的数据，拒绝函数、线程、userdata、循环表及不能无损表示的值。
 * 类型不符、内容损坏或转换失败时抛出 IllegalArgumentException，不能静默改成 nil。
 */
public interface LuaDataCodec {
    /** 将隔离的 Lua 数据编码为该类型的字节内容，不含类型头。 */
    byte[] encodeLua(LuaValue value);

    /** 解码为独立的 Lua 数据，不得返回 Java null。 */
    LuaValue decodeLua(byte[] bytes);
}
