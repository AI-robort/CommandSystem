package org.blackhuhu.commandsystem.subsystem.database.lua_code_library;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;

import java.util.*;

/** 快照只记录值和入口。复制外部实现时一并检查键、路径和重复的调用标识。 */
final class LuaSnapshots {
    private LuaSnapshots() {}

    static String name(String text) {
        if (text == null || text.isBlank()) throw new IllegalArgumentException("Lua 名称或路径为空");
        return text;
    }

    record Call(UUID callId, UUID refKey, String rootPath, List<String> aliases, String function,
                List<DataValue> arguments, List<LuaCommandLog.Step> commands) implements LuaRef.Invocation {
        Call {
            Objects.requireNonNull(callId);
            Objects.requireNonNull(refKey);
            name(rootPath);
            name(function);
            aliases = List.copyOf(aliases);
            aliases.forEach(LuaSnapshots::name);
            arguments = List.copyOf(arguments);
            commands = List.copyOf(commands);
        }

        Call(UUID callId, UUID refKey, String rootPath, List<String> aliases, String function, List<DataValue> arguments) {
            this(callId, refKey, rootPath, aliases, function, arguments, List.of());
        }

        Call(LuaRef.Invocation source) {
            this(source, commandsOf(source));
        }

        Call(LuaRef.Invocation source, List<LuaCommandLog.Step> commands) {
            this(source.callId(), source.refKey(), source.rootPath(), source.aliases(), source.function(),
                    source.arguments(), commands);
        }

        static List<LuaCommandLog.Step> commandsOf(LuaRef.Invocation source) {
            return source instanceof Call saved ? saved.commands : List.of();
        }
    }

    record Node(String path, DataObject values, Map<String, LuaRef.ValueSnapshot> children) implements LuaRef.ValueSnapshot {
        Node {
            name(path);
            Objects.requireNonNull(values);
            children = Collections.unmodifiableMap(new LinkedHashMap<>(children));
        }

        static Node copy(LuaRef.ValueSnapshot source, int depth, int[] count) {
            if (depth > 128 || ++count[0] > 65536) throw new IllegalArgumentException("Lua 值树超限");
            var children = new LinkedHashMap<String, LuaRef.ValueSnapshot>();
            source.children().forEach((key, child) -> children.put(name(key), copy(child, depth + 1, count)));
            return new Node(source.path(), source.values(), children);
        }
    }

    record Ref(UUID refKey, LuaRef.ValueSnapshot root, boolean closing) implements LuaRef.Snapshot {
        static boolean isClosing(LuaRef.Snapshot saved) {
            return saved instanceof Ref internal && internal.closing;
        }
    }
    record Library(Map<UUID, LuaRef.Snapshot> refs, List<LuaRef.Invocation> pendingCalls) implements LuaCodeLibrary.Snapshot {
        Library {
            refs = Collections.unmodifiableMap(new LinkedHashMap<>(refs));
            pendingCalls = List.copyOf(pendingCalls);
        }
    }
}
