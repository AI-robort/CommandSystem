package org.blackhuhu.commandsystem.database.lua;

import org.blackhuhu.commandsystem.api.subsystem.lua.LuaPrivateFunctionTable;
import org.blackhuhu.commandsystem.api.subsystem.lua.LuaSlice;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.LuaFunction;
import org.blackhuhu.commandsystem.subsystem.lua.LuaFunctions;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** 与签发的 Ref 同寿命。写入只改本表，查询不构造公共宿主，也不在锁内调用业务函数。 */
final class PrivateFunctions implements LuaPrivateFunctionTable, LuaSlice.Hosts {
    private static final Pattern KEY = Pattern.compile("[^.\\s\\x00]+(?:\\.[^.\\s\\x00]+)+", Pattern.UNICODE_CHARACTER_CLASS);
    private final ConcurrentSkipListMap<String, LuaFunction> entries = new ConcurrentSkipListMap<>();
    private final BooleanSupplier live;
    private final LuaFunctions common;

    PrivateFunctions(BooleanSupplier live, LuaFunctions common) {
        this.live = live;
        this.common = common;
    }

    private void check(String key) {
        if (!KEY.matcher(key).matches()) throw new IllegalArgumentException("私有函数键需要组名和方法名 " + key);
        if (!live.getAsBoolean()) throw new IllegalStateException("Lua 私有函数表已失效");
    }

    @Override public synchronized void put(String key, LuaFunction function) {
        Objects.requireNonNull(function);
        check(key);
        // 同名方法可局部替换，但不能把函数变成组或吞掉已有组的成员。
        if (common.hasGroup(key) || containsGroup(key))
            throw new IllegalArgumentException("函数键已作为组使用 " + key);
        for (int dot = key.indexOf('.'); dot >= 0; dot = key.indexOf('.', dot + 1)) {
            var name = key.substring(0, dot);
            if (entries.containsKey(name) || common.has(name))
                throw new IllegalArgumentException("函数组与已有函数同名 " + name);
        }
        entries.put(key, function);
    }

    @Override public Optional<LuaFunction> get(String key) {
        check(key);
        return Optional.ofNullable(entries.get(key));
    }

    @Override public synchronized boolean remove(String key) {
        check(key);
        return entries.remove(key) != null;
    }

    private boolean containsGroup(String name) {
        if (entries.isEmpty()) return false;
        var prefix = name + ".";
        var first = entries.ceilingKey(prefix);
        return first != null && first.startsWith(prefix);
    }

    @Override public boolean hasGroup(String name) {
        return containsGroup(name) && live.getAsBoolean();
    }

    @Override public LuaFunction find(String name) {
        var function = entries.get(name);
        return function != null && live.getAsBoolean() ? function : null;
    }

    synchronized void close() { entries.clear(); }
}
