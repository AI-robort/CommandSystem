package org.blackhuhu.commandsystem.subsystem.database.server;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import org.blackhuhu.commandsystem.subsystem.database.PackFixtures;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.auto_register.control_pack.ControlPackImpl;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.UUID;

/** 用原版压缩 NBT 往返验证多账号绑定，无需创建真实世界。 */
public final class AccountSavedDataCheck {
    public static void main(String[] args) throws IOException {
        try (var packs = new PackFixtures("PackA")) {
            verify(packs);
        }
    }

    private static void verify(PackFixtures packs) throws IOException {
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
            check(old.forPlayer(player).account().getInt("level") == 21);
        }
        packs.install(first);
        PackFixtures.connect(first, player);
        first.forPlayer(player).selectControlPack("custom:PackA");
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
        try {
            second.forPlayer(player).fileRoot(ControlPack.KEY);
            throw new AssertionError("未注册的来源不应提供文件根");
        } catch (IllegalArgumentException expected) {}
        second.registerDatabaseMethod(ControlPack.KEY, () -> ControlPackImpl.class);
        check(!loaded.isDirty());
        check(second.accountByPlayer(player).orElseThrow() == second.account(b).orElseThrow());
        check(second.forPlayer(player).account().getInt("level") == 21);
        check(second.forPlayer(player).account().getString(ControlPack.ACCOUNT_FIELD).equals("custom:PackA"));
        check(!second.forPlayer(player).fileRoot(ControlPack.KEY).available());
        packs.install(second);
        check(!second.forPlayer(player).fileRoot(ControlPack.KEY).available());
        PackFixtures.connect(second, player);
        check(second.forPlayer(player).fileRoot(ControlPack.KEY).available());
        check(second.account(a).orElseThrow().revision().equals(snapshot.revision()));
        second.bindAccount(player, a);
        check(loaded.isDirty() && second.forPlayer(player).account().getInt("level") == 9);
        check(!second.forPlayer(player).fileRoot(ControlPack.KEY).available());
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
