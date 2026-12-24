package org.blackhuhu.commandsystem.util;

import org.jetbrains.annotations.ApiStatus;

import java.util.Set;
import java.util.regex.Pattern;

/** 文件导入别名和页面事件形参共用的 Lua 名称规则。 */
@ApiStatus.Internal
public final class LuaIdentifier {
    private static final Pattern NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Set<String> RESERVED = Set.of(
            "and", "break", "do", "else", "elseif", "end", "false", "for", "function",
            "goto", "if", "in", "local", "nil", "not", "or", "repeat", "return", "then",
            "true", "until", "while", "_ENV");

    private LuaIdentifier() {}

    public static boolean isBindable(String name) {
        return NAME.matcher(name).matches() && !RESERVED.contains(name);
    }
}
