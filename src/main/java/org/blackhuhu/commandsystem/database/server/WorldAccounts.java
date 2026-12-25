package org.blackhuhu.commandsystem.database.server;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.saveddata.SavedData;
import org.blackhuhu.commandsystem.database.table.NodeSnapshot;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;
import org.jetbrains.annotations.ApiStatus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/** 一个主世界一份保存数据。快照按路径分段存放，不载入业务实例，不序列化运行时引用。 */
@ApiStatus.Internal
public final class WorldAccounts extends SavedData {
    public static final Factory<WorldAccounts> FACTORY = new Factory<>(WorldAccounts::new, WorldAccounts::read);

    public record Image(UUID system, Map<UUID, UUID> bindings, Map<UUID, Map<List<String>, NodeSnapshot>> tables,
                        List<UUID> uncontrolled) {
        public Image(UUID system, Map<UUID, UUID> bindings, Map<UUID, Map<List<String>, NodeSnapshot>> tables) {
            this(system, bindings, tables, List.of());
        }

        public Image {
            // 旧存档没有释放顺序，按原表顺序补录。控制关系始终以 players 为准。
            var free = new LinkedHashSet<>(tables.keySet());
            free.remove(system);
            free.removeAll(bindings.values());
            var ordered = new ArrayList<UUID>();
            for (var id : uncontrolled) if (free.remove(id)) ordered.add(id);
            ordered.addAll(free);
            uncontrolled = List.copyOf(ordered);
            bindings = Map.copyOf(bindings);
            tables = Map.copyOf(tables);
        }
    }

    private final ProducerStamp changes = new ProducerStamp();
    private volatile long saved;
    private volatile Image last;
    private volatile Supplier<Image> live;

    public WorldAccounts() {
        UUID system = UUID.randomUUID();
        last = new Image(system, Map.of(), Map.of(system, Map.of()));
        changed();
    }

    private WorldAccounts(Image initial) { last = initial; }

    public Image last() { return last; }
    public void attach(Supplier<Image> live) { this.live = live; }
    public void changed() { changes.now(); }

    public void freeze(Image finalImage) {
        last = finalImage;
        live = null;
        changed();
    }

    @Override public boolean isDirty() { return super.isDirty() || changes.value() != saved; }

    @Override public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        // 游戏会在调用结束后清除普通脏位。另记本次开始的刻度，写盘期间的新提交留到下一轮。
        long revision = changes.value();
        var source = live;
        var image = source == null ? last : source.get();
        tag.putUUID("system", image.system());
        var players = new CompoundTag();
        image.bindings().forEach((player, account) -> players.putUUID(player.toString(), account));
        tag.put("players", players);
        var free = new ListTag();
        image.uncontrolled().forEach(id -> free.add(StringTag.valueOf(id.toString())));
        tag.put("uncontrolled", free);

        // 沿用已有世界的字段布局。系统表在根节点，玩家表按 UUID 保存在 accounts 列表。
        var accounts = new ListTag();
        image.tables().forEach((id, records) -> {
            var owner = tag;
            if (!id.equals(image.system())) {
                owner = new CompoundTag();
                owner.putUUID("id", id);
                accounts.add(owner);
            }
            var entries = new ListTag();
            records.forEach((path, snapshot) -> {
                var entry = new CompoundTag();
                var names = new ListTag();
                path.forEach(name -> names.add(StringTag.valueOf(name)));
                entry.put("path", names);
                if (snapshot.data() != null) entry.putByteArray("data", snapshot.data().clone());
                if (!snapshot.configs().isEmpty()) {
                    var configs = new CompoundTag();
                    snapshot.configs().forEach((name, bytes) -> configs.putByteArray(name, bytes.clone()));
                    entry.put("configs", configs);
                }
                entries.add(entry);
            });
            if (!entries.isEmpty()) owner.put("storage", entries);
        });
        tag.put("accounts", accounts);
        last = image;
        saved = revision;
        return tag;
    }

    public static WorldAccounts read(CompoundTag tag, HolderLookup.Provider registries) {
        if (!tag.hasUUID("system") || !(tag.get("accounts") instanceof ListTag accounts)
                || !(tag.get("players") instanceof CompoundTag players))
            throw new IllegalArgumentException("未知账号存档格式");
        UUID system = tag.getUUID("system");
        var tables = new LinkedHashMap<UUID, Map<List<String>, NodeSnapshot>>();
        tables.put(system, records(tag));
        for (var raw : accounts) {
            if (!(raw instanceof CompoundTag owner) || !owner.hasUUID("id")
                    || tables.putIfAbsent(owner.getUUID("id"), records(owner)) != null)
                throw new IllegalArgumentException("玩家账号丢失或重复");
        }
        var bindings = new LinkedHashMap<UUID, UUID>();
        for (String key : players.getAllKeys()) {
            var target = players.getUUID(key);
            if (target.equals(system) || !tables.containsKey(target))
                throw new IllegalArgumentException("玩家绑定指向无效账号");
            bindings.put(UUID.fromString(key), target);
        }
        var free = new ArrayList<UUID>();
        for (var item : tag.getList("uncontrolled", Tag.TAG_STRING))
            free.add(UUID.fromString(item.getAsString()));
        return new WorldAccounts(new Image(system, bindings, tables, free));
    }

    private static Map<List<String>, NodeSnapshot> records(CompoundTag owner) {
        if (!owner.contains("storage")) return Map.of();
        if (!(owner.get("storage") instanceof ListTag entries)) throw new IllegalArgumentException("存储列表错误");
        var records = new LinkedHashMap<List<String>, NodeSnapshot>();
        for (var raw : entries) {
            if (!(raw instanceof CompoundTag entry) || !(entry.get("path") instanceof ListTag names)
                    || names.isEmpty() || names.getElementType() != Tag.TAG_STRING)
                throw new IllegalArgumentException("账号存档路径错误");
            var path = new ArrayList<String>();
            for (var name : names) {
                if (name.getAsString().isBlank()) throw new IllegalArgumentException("存档路径包含空键");
                path.add(name.getAsString());
            }
            var configs = new LinkedHashMap<String, byte[]>();
            var saved = entry.getCompound("configs");
            for (String name : saved.getAllKeys()) configs.put(name, saved.getByteArray(name).clone());
            byte[] data = entry.contains("data", Tag.TAG_BYTE_ARRAY) ? entry.getByteArray("data").clone() : null;
            if (data == null && configs.isEmpty() || records.put(List.copyOf(path), new NodeSnapshot(data, configs)) != null)
                throw new IllegalArgumentException("账号存档路径为空或重复 " + path);
        }
        return Map.copyOf(records);
    }
}
