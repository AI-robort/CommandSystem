package org.blackhuhu.commandsystem.api.sub_system.lua.lua_share;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;
import org.squiddev.cobalt.LuaTable;

/**
 * LuaMailboxEntry —— 邮箱数据容器（黑板条目）：数据 + 写入者记录。
 *
 * <p>黑板（{@link LuaMailbox}）存的就是本容器：值之外还记录<b>是哪个实例
 * 记下它的</b>（{@link #author()}）——删改资格的判定依据。
 *
 * <p><b>可见面：</b>本容器属于 Java 宿主面。脚本侧的"查"只返回数据快照
 * （见 {@link LuaMailbox#functions()}），不暴露写入者身份——否则只读黑板的人
 * 就能拿到写入者的完整引用（可写它的数据、调它的函数），把"谁写的"
 * 变成"可以操作谁"。
 */
public interface LuaMailboxEntry {

    /**
     * 条目数据（快照）。
     *
     * <p>返回的是脱离邮箱存储的深拷贝：读者对返回表的修改不改变黑板内容。
     *
     * @return 数据快照（不为 null）
     */
    LuaTable value();

    /**
     * 记下本条目的实例（写入者）——只有它有资格删改本条目。
     *
     * <p>仅 Java 宿主面可见；不随 {@link LuaMailbox#functions()} 的"查"暴露给脚本。
     *
     * @return 写入者实例（不为 null）
     */
    LuaRef author();
}
