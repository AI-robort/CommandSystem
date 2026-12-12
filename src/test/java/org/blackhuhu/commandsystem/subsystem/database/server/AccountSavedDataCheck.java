package org.blackhuhu.commandsystem.subsystem.database.server;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaRef;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.database.lua_code_library.LuaSaveCodec;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry.CONTROL_PACK_KEY;

/** 用原版压缩 NBT 往返验证多账号绑定，无需创建真实世界。 */
public final class AccountSavedDataCheck {
    public static void main(String[] args) throws IOException {
        var objects = DataObjectTypeRegister.builtins().create();
        var data = new AccountSavedData(objects, null);
        var first = data.database();
        UUID player = UUID.randomUUID(), a = UUID.randomUUID(), b = UUID.randomUUID();
        var snapshot = objects.builder().put("playerId", player).put("accountId", a).put("level", 9).build();
        first.putAccount(a, snapshot);
        first.putAccount(b, snapshot.with("accountId", b).with("level", 21));
        first.bindAccount(player, b);
        check(data.isDirty());
        var legacy = data.save(new CompoundTag(), null);
        legacy.putInt("format", 1);
        try (var old = new AccountSavedData(objects, legacy).database()) {
            check(old.snapshot().lua().isEmpty() && old.forPlayer(player).account().getInt("level") == 21);
            check(old.forPlayer(player).account().get(CONTROL_PACK_KEY).isEmpty());
        }
        // 不装配控制包模块，缺少对应内容时也必须保留账号选择。
        first.putAccount(b, first.account(b).orElseThrow().with(CONTROL_PACK_KEY, "custom.missing"));
        check(data.isDirty());
        var lua = luaSnapshot(objects);
        first.restoreLua(a, lua);
        var bytes = new ByteArrayOutputStream();
        NbtIo.writeCompressed(data.save(new CompoundTag(), null), bytes);
        check(!data.isDirty());
        first.close();
        var tag = NbtIo.readCompressed(new ByteArrayInputStream(bytes.toByteArray()), NbtAccounter.create(1 << 20));
        var loaded = new AccountSavedData(objects, tag);
        var second = loaded.database();
        check(!loaded.isDirty());
        check(second.accountByPlayer(player).orElseThrow() == second.account(b).orElseThrow());
        check(second.forPlayer(player).account().getInt("level") == 21);
        check(second.forPlayer(player).account().getString(CONTROL_PACK_KEY).equals("custom.missing"));
        check(second.account(a).orElseThrow().revision().equals(snapshot.revision()));
        check(second.snapshot().lua().keySet().equals(java.util.Set.of(a)));
        second.bindAccount(player, a);
        check(loaded.isDirty() && second.forPlayer(player).account().getInt("level") == 9);
        // 不装配后端或文件网。仅切换账号再保存，仍须保留未访问过的 Lua 存档。
        var savedAgain = loaded.save(new CompoundTag(), null);
        try (var third = new AccountSavedData(objects, savedAgain).database()) {
            verifyLua(lua, third.snapshot().lua().get(a));
            check(third.forPlayer(player).account().get(CONTROL_PACK_KEY).isEmpty());
            check(third.account(b).orElseThrow().getString(CONTROL_PACK_KEY).equals("custom.missing"));
        }
        rejectCorruption(lua, objects);
        second.close();
        tag.getList("accounts", Tag.TAG_COMPOUND).getCompound(0).putUUID("id", UUID.randomUUID());
        try {
            new AccountSavedData(objects, tag).database();
            throw new AssertionError("损坏的索引键不应被接受");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("UUID"));
        }
        System.out.println("AccountSavedDataCheck passed");
    }

    private static LuaCodeLibrary.Snapshot luaSnapshot(DataObjectCodec objects) {
        record Node(String path, DataObject values, Map<String, LuaRef.ValueSnapshot> children)
                implements LuaRef.ValueSnapshot {}
        record Ref(UUID refKey, LuaRef.ValueSnapshot root) implements LuaRef.Snapshot {}
        record Call(UUID callId, UUID refKey, String rootPath, List<String> aliases, String function,
                    List<DataValue> arguments) implements LuaRef.Invocation {}
        record Library(Map<UUID, LuaRef.Snapshot> refs, List<LuaRef.Invocation> pendingCalls)
                implements LuaCodeLibrary.Snapshot {}
        var fields = objects.builder().putNull("gone").putAll(Map.of("a.b", 42)).build();
        var child = new Node("common.lua", fields, Map.of());
        var other = new Node("common.lua", fields.with("score", 7), Map.of());
        var root = new Node("main.lua", fields, Map.of("left", child, "right", other));
        var running = new Ref(UUID.randomUUID(), root);
        var idle = new Ref(UUID.randomUUID(), child);
        var args = List.of(fields.values().get("a.b"), fields.values().get("gone"));
        var first = new Call(UUID.randomUUID(), running.refKey(), root.path(), List.of("right"), "go", args);
        var second = new Call(UUID.randomUUID(), running.refKey(), root.path(), List.of(), "stop", List.of());
        return new Library(Map.of(running.refKey(), running, idle.refKey(), idle), List.of(first, second));
    }

    private static void verifyLua(LuaCodeLibrary.Snapshot original, LuaCodeLibrary.Snapshot copy) {
        check(copy.refs().keySet().equals(original.refs().keySet()));
        check(copy.pendingCalls().size() == 2);
        for (int i = 0; i < 2; i++) {
            var before = original.pendingCalls().get(i);
            var after = copy.pendingCalls().get(i);
            check(before.callId().equals(after.callId()) && before.refKey().equals(after.refKey()));
            check(before.aliases().equals(after.aliases()) && before.rootPath().equals(after.rootPath()));
            check(before.function().equals(after.function()) && before.arguments().equals(after.arguments()));
        }
        var call = copy.pendingCalls().getFirst();
        var root = copy.refs().get(call.refKey()).root();
        check(root.values().values().get("gone").isNull() && root.values().values().containsKey("a.b"));
        check(call.arguments().size() == 2 && call.arguments().getLast().isNull());
        check(root.children().get("right").values().getInt("score") == 7);
        check(root.children().get("left").values().get("score").isEmpty());
    }

    private static void rejectCorruption(LuaCodeLibrary.Snapshot snapshot, DataObjectCodec objects) {
        var tag = LuaSaveCodec.encode(snapshot, objects);
        var calls = tag.getList("calls", Tag.TAG_COMPOUND);
        calls.getCompound(1).putUUID("id", calls.getCompound(0).getUUID("id"));
        try {
            LuaSaveCodec.decode(tag, objects);
            throw new AssertionError("重复的重跑标识应被拒绝");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("待重跑请求"));
        }
    }

    private static void check(boolean valid) {
        if (!valid) throw new AssertionError("账号存档或绑定不一致");
    }
}
