package org.blackhuhu.commandsystem.database.server;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.saveddata.SavedData;
import org.blackhuhu.commandsystem.database.table.StorageSnapshot;
import org.jetbrains.annotations.ApiStatus;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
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
    private final Map<UUID, Map<List<String>, StorageSnapshot>> modules = new HashMap<>();
    private volatile Runnable beforeSave;

    public AccountSavedData() {
        snapshot = new Snapshot(UUID.randomUUID(), Set.of(), Map.of());
        setDirty();
    }

    public Snapshot snapshot() { return snapshot; }

    public synchronized void store(Set<UUID> accounts, Map<UUID, UUID> players) {
        var next = new Snapshot(snapshot.system(), accounts, players);
        if (!next.equals(snapshot)) {
            modules.keySet().removeIf(id -> !id.equals(next.system()) && !next.accounts().contains(id));
            snapshot = next;
            setDirty();
        }
    }

    public synchronized Map<List<String>, StorageSnapshot> modules(UUID id) {
        return modules.getOrDefault(id, Map.of());
    }

    public synchronized void storeModules(UUID id, Map<List<String>, StorageSnapshot> data) {
        if (!id.equals(snapshot.system()) && !snapshot.accounts().contains(id))
            throw new IllegalStateException("存档账号不存在 " + id);
        if (modules(id).equals(data)) return;
        if (data.isEmpty()) modules.remove(id);
        else modules.put(id, Map.copyOf(data));
        setDirty();
    }

    public void beforeSave(Runnable action) { beforeSave = action; }

    /** DimensionDataStorage 每轮保存都会调用此入口，在 SavedData 判断脏状态前采集快照。 */
    @Override public void save(File file, HolderLookup.Provider lookup) {
        var action = beforeSave;
        if (action != null) {
            try {
                action.run();
            } catch (RuntimeException failure) {
                // 坏模块保留上一份快照，不能阻止其他账号和整个世界保存。
                System.getLogger(AccountSavedData.class.getName()).log(System.Logger.Level.ERROR,
                        "自动保存账号存储时遇到错误", failure);
            }
        }
        super.save(file, lookup);
    }

    @Override public synchronized CompoundTag save(CompoundTag tag, HolderLookup.Provider lookup) {
        Snapshot state = snapshot;
        tag.putUUID("system", state.system());
        writeModules(tag, state.system());
        var accounts = new ListTag();
        state.accounts().forEach(id -> {
            var account = new CompoundTag();
            account.putUUID("id", id);
            writeModules(account, id);
            accounts.add(account);
        });
        tag.put("accounts", accounts);
        var bindings = new CompoundTag();
        state.players().forEach((player, account) -> bindings.putUUID(player.toString(), account));
        tag.put("players", bindings);
        return tag;
    }

    /** 路径按段保存，顶层键 "a/b" 与 a 的下属键 b 各有自己的快照。 */
    private void writeModules(CompoundTag owner, UUID id) {
        var data = modules(id);
        if (data.isEmpty()) return;
        var entries = new ListTag();
        data.forEach((path, snapshot) -> {
            var entry = new CompoundTag();
            var keys = new ListTag();
            path.forEach(key -> keys.add(StringTag.valueOf(key)));
            entry.put("path", keys);
            entry.putByteArray("data", snapshot.bytes());
            entries.add(entry);
        });
        owner.put("storage", entries);
    }

    private void readModules(CompoundTag owner, UUID id) {
        if (!owner.contains("storage")) return; // 兼容仅有账号和绑定的旧世界
        if (!(owner.get("storage") instanceof ListTag entries)) throw new IllegalArgumentException("无效存储列表");
        var data = new HashMap<List<String>, StorageSnapshot>();
        for (var raw : entries) {
            if (!(raw instanceof CompoundTag entry) || !(entry.get("path") instanceof ListTag path)
                    || path.isEmpty() || path.getElementType() != Tag.TAG_STRING)
                throw new IllegalArgumentException("存档路径无效 " + id);
            var keys = new ArrayList<String>(path.size());
            for (var key : path) {
                if (key.getAsString().isBlank()) throw new IllegalArgumentException("存储键为空");
                keys.add(key.getAsString());
            }
            var value = new StorageSnapshot(entry.getByteArray("data"));
            if (data.putIfAbsent(List.copyOf(keys), value) != null)
                throw new IllegalArgumentException("重复的存档路径 " + id + " / " + keys);
        }
        if (!data.isEmpty()) modules.put(id, Map.copyOf(data));
    }

    public static AccountSavedData load(CompoundTag tag) {
        var saved = new AccountSavedData();
        UUID system = tag.getUUID("system");
        saved.readModules(tag, system);
        var accounts = new HashSet<UUID>();
        for (var item : tag.getList("accounts", Tag.TAG_COMPOUND)) {
            var account = (CompoundTag) item;
            var id = account.getUUID("id");
            if (!accounts.add(id)) throw new IllegalArgumentException("重复的存档账号 " + id);
            saved.readModules(account, id);
        }
        var players = new HashMap<UUID, UUID>();
        var bindings = tag.getCompound("players");
        for (String player : bindings.getAllKeys()) players.put(UUID.fromString(player), bindings.getUUID(player));
        saved.snapshot = new Snapshot(system, accounts, players);
        saved.setDirty(false);
        return saved;
    }
}
