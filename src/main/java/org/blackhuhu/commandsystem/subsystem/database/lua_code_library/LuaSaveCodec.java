package org.blackhuhu.commandsystem.subsystem.database.lua_code_library;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;
import org.blackhuhu.commandsystem.auto_register.data_object_type_register.BuiltinCodecs;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 双端共用的值树和原始调用。版本 2 增加平滑关闭标记和在途调用的指令回执。 */
public final class LuaSaveCodec {
    private static final int FORMAT = 2;

    private LuaSaveCodec() {}

    public static CompoundTag encode(LuaCodeLibrary.Snapshot snapshot, DataObjectCodec objects) {
        var result = new CompoundTag();
        result.putInt("format", FORMAT);
        var refs = new ListTag();
        snapshot.refs().forEach((id, ref) -> {
            if (!id.equals(ref.refKey())) throw new IllegalArgumentException("Lua Ref 存档键不一致");
            var tag = new CompoundTag();
            tag.putUUID("id", id);
            tag.putBoolean("closing", LuaSnapshots.Ref.isClosing(ref));
            tag.put("nodes", encodeTree(ref.root(), objects));
            refs.add(tag);
        });
        result.put("refs", refs);
        var calls = new ListTag();
        var ids = new HashSet<UUID>();
        for (var call : snapshot.pendingCalls()) {
            validateCall(snapshot.refs(), call, ids);
            var tag = new CompoundTag();
            tag.putUUID("id", call.callId());
            tag.putUUID("ref", call.refKey());
            tag.putString("root", call.rootPath());
            tag.putString("function", call.function());
            var aliases = new ListTag();
            for (String name : call.aliases()) aliases.add(StringTag.valueOf(name));
            tag.put("aliases", aliases);
            tag.putByteArray("arguments", objects.encode(objects.builder().put("args", call.arguments()).build()));
            var commands = new ListTag();
            for (var command : LuaSnapshots.Call.commandsOf(call)) {
                var step = new CompoundTag();
                step.putByteArray("input", BuiltinCodecs.utf8(command.input()));
                if (command.reply() != null) step.putByteArray("reply", objects.encode(command.reply()));
                commands.add(step);
            }
            tag.put("commands", commands);
            calls.add(tag);
        }
        result.put("calls", calls);
        return result;
    }

    // 用父节点下标而非递归 NBT 表达层级，长导入链不会消耗 NBT 嵌套深度。
    private static ListTag encodeTree(LuaRef.ValueSnapshot root, DataObjectCodec objects) {
        record Entry(int parent, String alias, LuaRef.ValueSnapshot node) {}
        var entries = new ArrayList<Entry>();
        entries.add(new Entry(-1, "", root));
        var nodes = new ListTag();
        for (int i = 0; i < entries.size(); i++) {
            var entry = entries.get(i);
            var node = entry.node();
            var tag = new CompoundTag();
            tag.putInt("parent", entry.parent());
            tag.putString("alias", entry.alias());
            tag.putString("path", node.path());
            tag.putByteArray("values", objects.encode(node.values()));
            nodes.add(tag);
            for (var child : node.children().entrySet()) entries.add(new Entry(i, child.getKey(), child.getValue()));
        }
        return nodes;
    }

    public static LuaCodeLibrary.Snapshot decode(CompoundTag tag, DataObjectCodec objects) {
        int format = tag.getInt("format");
        if (format != 1 && format != FORMAT) throw new IllegalArgumentException("无法识别 Lua 存档格式");
        var refs = new LinkedHashMap<UUID, LuaRef.Snapshot>();
        for (var element : list(tag, "refs", Tag.TAG_COMPOUND)) {
            var entry = (CompoundTag) element;
            UUID id = entry.getUUID("id");
            if (format >= 2 && !entry.contains("closing", Tag.TAG_BYTE)) {
                throw new IllegalArgumentException("Lua Ref 缺少关闭状态 " + id);
            }
            var ref = new LuaSnapshots.Ref(id, decodeTree(list(entry, "nodes", Tag.TAG_COMPOUND), objects),
                    format >= 2 && entry.getBoolean("closing"));
            if (refs.putIfAbsent(id, ref) != null) throw new IllegalArgumentException("Lua Ref 重复 " + id);
        }
        var calls = new ArrayList<LuaRef.Invocation>();
        var ids = new HashSet<UUID>();
        for (var element : list(tag, "calls", Tag.TAG_COMPOUND)) {
            var entry = (CompoundTag) element;
            var aliases = list(entry, "aliases", Tag.TAG_STRING).stream().map(Tag::getAsString).toList();
            var arguments = objects.decode(entry.getByteArray("arguments")).getList("args");
            var commands = new ArrayList<LuaCommandLog.Step>();
            if (format >= 2) {
                ListTag steps = list(entry, "commands", Tag.TAG_COMPOUND);
                if (steps.size() > objects.limits().elements()) throw new IllegalArgumentException("Lua 指令记录过多");
                for (var item : steps) {
                    var step = (CompoundTag) item;
                    if (!step.contains("input", Tag.TAG_BYTE_ARRAY)
                            || step.contains("reply") && !step.contains("reply", Tag.TAG_BYTE_ARRAY)) {
                        throw new IllegalArgumentException("Lua 指令记录损坏");
                    }
                    commands.add(new LuaCommandLog.Step(BuiltinCodecs.text(step.getByteArray("input")),
                            step.contains("reply") ? objects.decode(step.getByteArray("reply")) : null));
                }
            }
            var call = new LuaSnapshots.Call(entry.getUUID("id"), entry.getUUID("ref"), entry.getString("root"),
                    aliases, entry.getString("function"), arguments, commands);
            validateCall(refs, call, ids);
            calls.add(call);
        }
        return new LuaSnapshots.Library(refs, calls);
    }

    private static void validateCall(Map<UUID, LuaRef.Snapshot> refs, LuaRef.Invocation call, Set<UUID> ids) {
        var ref = refs.get(call.refKey());
        if (!ids.add(call.callId()) || ref == null || !ref.root().path().equals(call.rootPath())
                || call.function().isBlank()) throw new IllegalArgumentException("Lua 待重跑请求无效 " + call.callId());
        var target = ref.root();
        for (String alias : call.aliases()) {
            target = target.children().get(alias);
            if (target == null) throw new IllegalArgumentException("Lua 待重跑路径无效 " + alias);
        }
    }

    private static LuaRef.ValueSnapshot decodeTree(ListTag entries, DataObjectCodec objects) {
        if (entries.isEmpty()) throw new IllegalArgumentException("Lua Ref 缺少根节点");
        record Branch(String path, DataObject values, Map<String, Integer> children) {}
        var branches = new ArrayList<Branch>();
        for (int i = 0; i < entries.size(); i++) {
            var tag = entries.getCompound(i);
            int parent = tag.getInt("parent");
            String alias = tag.getString("alias");
            String path = tag.getString("path");
            if (!tag.contains("parent", Tag.TAG_INT) || path.isBlank() || (i == 0
                    ? parent != -1 || !alias.isEmpty() : parent < 0 || parent >= i || alias.isBlank())) {
                throw new IllegalArgumentException("Lua Ref 节点无效 " + i);
            }
            if (i != 0 && branches.get(parent).children().putIfAbsent(alias, i) != null) {
                throw new IllegalArgumentException("Lua Ref 导入别名重复 " + alias);
            }
            branches.add(new Branch(path, objects.decode(tag.getByteArray("values")), new LinkedHashMap<>()));
        }
        var nodes = new LuaSnapshots.Node[entries.size()];
        for (int i = nodes.length - 1; i >= 0; i--) {
            var branch = branches.get(i);
            var children = new LinkedHashMap<String, LuaRef.ValueSnapshot>();
            branch.children().forEach((name, index) -> children.put(name, nodes[index]));
            nodes[i] = new LuaSnapshots.Node(branch.path(), branch.values(), children);
        }
        return nodes[0];
    }

    private static ListTag list(CompoundTag owner, String key, int type) {
        if (!(owner.get(key) instanceof ListTag list) || !list.isEmpty() && list.getElementType() != type) {
            throw new IllegalArgumentException("Lua 存档列表损坏 " + key);
        }
        return list;
    }
}
