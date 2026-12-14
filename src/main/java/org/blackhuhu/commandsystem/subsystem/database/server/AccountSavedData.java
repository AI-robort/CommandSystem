package org.blackhuhu.commandsystem.subsystem.database.server;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.storage.LevelResource;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.UUID;

import static org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry.PLAYER_ID;

/** 主世界保存账号资料和选中状态。旧存档中其他模块写入的字段按账号原样保留。 */
public final class AccountSavedData extends SavedData {
    private static final int FORMAT = 2;
    private static final String NAME = Commandsystem.MODID + "_accounts";

    private final DataObjectCodec objects;
    private final Map<UUID, CompoundTag> extensions = new HashMap<>();
    private CompoundTag pending;
    private ServerDatabaseRegistryImpl database;
    private long savedRevision;

    AccountSavedData(DataObjectCodec objects, CompoundTag pending) {
        this.objects = objects;
        this.pending = pending;
    }

    public static ServerDatabaseRegistryImpl open(ServerLevel overworld, DataObjectCodec objects) {
        var factory = new SavedData.Factory<>(() -> new AccountSavedData(objects, null),
                (tag, provider) -> new AccountSavedData(objects, tag));
        // 在原版加载器返回后校验，避免它将反序列化异常当作找不到旧档，继而创建空表。
        Path world = overworld.getServer().getWorldPath(LevelResource.ROOT);
        Path directory = DatabasePaths.serverCache().resolve(DatabasePaths.worldId(world));
        return overworld.getDataStorage().computeIfAbsent(factory, NAME).database(directory);
    }

    ServerDatabaseRegistryImpl database() {
        return database(DatabasePaths.serverCache());
    }

    private ServerDatabaseRegistryImpl database(Path cacheDirectory) {
        if (database == null) {
            var restored = new ServerDatabaseRegistryImpl(cacheDirectory);
            if (pending != null) restore(pending, restored);
            database = restored;
            pending = null;
            savedRevision = restored.revision();
        }
        return database;
    }

    private void restore(CompoundTag tag, ServerDatabaseRegistryImpl target) {
        int format = tag.getInt("format");
        if ((format != 1 && format != FORMAT) || !(tag.get("accounts") instanceof ListTag entries)
                || !entries.isEmpty() && entries.getElementType() != Tag.TAG_COMPOUND) {
            throw new IllegalArgumentException("无法识别账号存档格式");
        }
        var players = new HashSet<UUID>();
        var selected = new HashMap<UUID, UUID>();
        for (int i = 0; i < entries.size(); i++) {
            CompoundTag entry = entries.getCompound(i);
            UUID id = entry.getUUID("id");
            if (target.account(id).isPresent()) throw new IllegalArgumentException("存档存在重复账号 " + id);
            var account = objects.decode(entry.getByteArray("snapshot"));
            target.restoreAccount(id, account);
            for (String key : entry.getAllKeys()) {
                if ("id".equals(key) || "snapshot".equals(key) || "selected".equals(key)) continue;
                extensions.computeIfAbsent(id, ignored -> new CompoundTag()).put(key, entry.get(key).copy());
            }
            UUID player = account.get(PLAYER_ID, UUID.class);
            players.add(player);
            if (entry.getBoolean("selected") && selected.put(player, id) != null) {
                throw new IllegalArgumentException("存档存在重复玩家绑定 " + player);
            }
        }
        if (!players.equals(selected.keySet())) throw new IllegalArgumentException("存档缺少玩家绑定");
        selected.forEach(target::bindAccount);
    }

    @Override
    public boolean isDirty() {
        return database != null && database.revision() != savedRevision;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider provider) {
        var index = database().snapshot();
        var entries = new ListTag();
        index.accounts().forEach((id, account) -> {
            var extra = extensions.get(id);
            var entry = extra == null ? new CompoundTag() : extra.copy();
            entry.putUUID("id", id);
            entry.putByteArray("snapshot", objects.encode(account));
            entry.putBoolean("selected", index.players().get(account.get(PLAYER_ID, UUID.class)) == account);
            entries.add(entry);
        });
        tag.putInt("format", FORMAT);
        tag.put("accounts", entries);
        savedRevision = index.revision();
        return tag;
    }
}
