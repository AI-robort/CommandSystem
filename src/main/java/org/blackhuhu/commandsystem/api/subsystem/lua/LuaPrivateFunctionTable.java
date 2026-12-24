package org.blackhuhu.commandsystem.api.subsystem.lua;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.LuaFunction;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;

import java.util.Optional;

/**
 * 每个 {@link luaRef} 独立持有一张私有 Java 函数表，所属的所有调用帧共用这张表。
 * 函数键沿用「组名.方法名」，例如 {@code mail.send}。本表独立于本端公共函数表。
 *
 * <p>替换或移除绑定后，后续按键查找时立即生效，包括挂起帧恢复后的查找。
 * 已经发出的异步调用继续等待原函数的结果。绑定随 Ref 销毁而失效，不写入世界存档。
 *
 * <p>各方法的键和函数均不能为空。传入 null 时抛出 {@link NullPointerException}，
 * 键格式无效时抛出 {@link IllegalArgumentException}。
 */
public interface LuaPrivateFunctionTable {
    /** 登记私有函数。同键已有绑定时替换该绑定。 */
    void put(String key, LuaFunction function);

    /** 只查本表的绑定，未登记时返回空。 */
    Optional<LuaFunction> get(String key);

    /** 移除本表中的绑定，实际移除时返回 true。 */
    boolean remove(String key);
}
