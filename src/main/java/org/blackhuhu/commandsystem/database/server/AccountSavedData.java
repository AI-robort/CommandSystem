package org.blackhuhu.commandsystem.database.server;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.ApiStatus;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 主世界数据只持有不可变快照，不序列化运行期的表、桥或连接。 */
@ApiStatus.Internal
public final class AccountSavedData extends SavedData {
    public static final String NAME = "commandsystem_accounts";
    public static final Factory<AccountSavedData> FACTORY =
            new Factory<>(AccountSavedData::new, (tag, lookup) -> load(tag));

    public record Snapshot(UUID system, Set<UUID> accounts, Map<UUID, UUID> players) {
        public Snapshot {
            accounts = Set.copyOf(accounts);
            players = Map.copyOf(players);
            if (accounts.contains(system) || !accounts.containsAll(players.values()))
                throw new IllegalArgumentException("玩家绑定无效或指向系统账号");
        }
    }

    private volatile Snapshot snapshot;

    public AccountSavedData() {
        snapshot = new Snapshot(UUID.randomUUID(), Set.of(), Map.of());
        setDirty();
    }

    public Snapshot snapshot() { return snapshot; }

    public void store(Set<UUID> accounts, Map<UUID, UUID> players) {
        var next = new Snapshot(snapshot.system(), accounts, players);
        if (!next.equals(snapshot)) {
            snapshot = next;
            setDirty();
        }
    }

    @Override public CompoundTag save(CompoundTag tag, HolderLookup.Provider lookup) {
        Snapshot state = snapshot;
        tag.putUUID("system", state.system());
        var accounts = new ListTag();
        state.accounts().forEach(id -> {
            var account = new CompoundTag();
            account.putUUID("id", id);
            accounts.add(account);
        });
        tag.put("accounts", accounts);
        var bindings = new CompoundTag();
        state.players().forEach((player, account) -> bindings.putUUID(player.toString(), account));
        tag.put("players", bindings);
        return tag;
    }

    public static AccountSavedData load(CompoundTag tag) {
        var accounts = new HashSet<UUID>();
        for (var item : tag.getList("accounts", Tag.TAG_COMPOUND)) accounts.add(((CompoundTag) item).getUUID("id"));
        var players = new HashMap<UUID, UUID>();
        var bindings = tag.getCompound("players");
        for (String player : bindings.getAllKeys()) players.put(UUID.fromString(player), bindings.getUUID(player));
        var saved = new AccountSavedData();
        saved.snapshot = new Snapshot(tag.getUUID("system"), accounts, players);
        saved.setDirty(false);
        return saved;
    }
}
