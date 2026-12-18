package org.blackhuhu.commandsystem.database.server;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;

import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromJava;
import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromMap;

/** 用原版压缩 NBT 往返验证多账号绑定，无需创建真实世界。 */
public final class AccountSavedDataCheck {
    public static void main(String[] args) throws IOException {
        var objects = DataObjectTypeRegister.builtins().create();
        var data = new AccountSavedData(objects, null);
        var first = data.database();
        UUID player = UUID.randomUUID(), a = UUID.randomUUID(), b = UUID.randomUUID();
        var snapshot = fromMap(objects, Map.of("playerId", player, "accountId", a, "level", 9));
        first.putAccount(a, snapshot);
        first.putAccount(b, snapshot.with("accountId", fromJava(objects, b)).with("level", fromJava(objects, 21)));
        first.bindAccount(player, b);
        check(data.isDirty());
        var legacy = data.save(new CompoundTag(), null);
        legacy.putInt("format", 1);
        for (Tag item : legacy.getList("accounts", Tag.TAG_COMPOUND)) {
            var accountTag = (CompoundTag) item;
            byte[] oldBytes = accountTag.getByteArray("snapshot");
            Arrays.fill(oldBytes, 4, 20, (byte) 0x65);
            accountTag.putByteArray("snapshot", oldBytes);
        }
        try (var old = new AccountSavedData(objects, legacy).database()) {
            check(old.forPlayer(player).account().get("level").orElseThrow().toJava(Long.class) == 21);
        }
        first.putAccount(b, first.account(b).orElseThrow().with("flag", fromJava(objects, true)));
        check(data.isDirty());
        var bytes = new ByteArrayOutputStream();
        NbtIo.writeCompressed(data.save(new CompoundTag(), null), bytes);
        check(!data.isDirty());
        first.close();
        var tag = NbtIo.readCompressed(new ByteArrayInputStream(bytes.toByteArray()), NbtAccounter.create(1 << 20));
        var original = tag.getList("accounts", Tag.TAG_COMPOUND).getCompound(0);
        var extension = new CompoundTag();
        extension.putString("name", "legacy");
        original.put("extra", extension);
        var loaded = new AccountSavedData(objects, tag);
        var second = loaded.database();
        check(!loaded.isDirty());
        check(second.accountByPlayer(player).orElseThrow().equals(second.account(b).orElseThrow()));
        check(second.forPlayer(player).account().get("level").orElseThrow().toJava(Long.class) == 21);
        check(second.forPlayer(player).account().get("flag").orElseThrow().toJava(Boolean.class));
        check(second.account(a).orElseThrow().values().equals(snapshot.values()));
        second.bindAccount(player, a);
        check(loaded.isDirty() && second.forPlayer(player).account().get("level").orElseThrow().toJava(Long.class) == 9);
        var savedAgain = loaded.save(new CompoundTag(), null).getList("accounts", Tag.TAG_COMPOUND);
        check(savedAgain.size() == 2);
        for (int i = 0; i < savedAgain.size(); i++) {
            var entry = savedAgain.getCompound(i);
            if (entry.getUUID("id").equals(original.getUUID("id"))) check(extension.equals(entry.get("extra")));
            else check(!entry.contains("extra"));
        }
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

    private static void check(boolean valid) {
        if (!valid) throw new AssertionError("账号存档或绑定不一致");
    }
}
