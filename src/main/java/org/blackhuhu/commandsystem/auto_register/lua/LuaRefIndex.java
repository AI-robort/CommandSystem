package org.blackhuhu.commandsystem.auto_register.lua;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.neoforged.neoforge.common.IOUtilities;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.*;
import java.util.function.BooleanSupplier;

/** 数据库存储只记录 UUID 和文件来源。Lua 协程、闭包、监听和运行期编号归后端持有。 */
@Version("1.0.0")
@RegisterDatabase(key = LuaRefIndex.KEY, side = Side.COMMON)
public final class LuaRefIndex implements Module {
    public static final String KEY = "lua_refs";
    public record Entry(String path, String pack) {}

    private Path file;
    private Map<UUID, Entry> entries;
    private boolean changed;

    /** 和文件网一样，调用方只能使用取得入口时绑定的账号存储。切换目录后旧视图失效。 */
    public synchronized View bound(Path directory, BooleanSupplier valid) {
        var next = directory.resolve("lua-refs.dat");
        if (!next.equals(file)) {
            saveOnRelease();
            file = next;
            entries = null;
        }
        return new View(valid);
    }

    public final class View {
        private final BooleanSupplier valid;
        private View(BooleanSupplier valid) { this.valid = valid; }

        private Map<UUID, Entry> records() {
            if (!valid.getAsBoolean()) throw new SecurityException("Lua 索引绑定已失效");
            if (entries == null) entries = load();
            return entries;
        }

        public Optional<Entry> find(UUID key) {
            synchronized (LuaRefIndex.this) {
                return Optional.ofNullable(records().get(key));
            }
        }

        public void add(UUID key, Entry value) {
            synchronized (LuaRefIndex.this) {
                if (records().putIfAbsent(key, value) != null) throw new IllegalStateException("重复的 refKey");
                changed = true;
            }
        }

        public void remove(UUID key) {
            synchronized (LuaRefIndex.this) {
                if (valid.getAsBoolean() && records().remove(key) != null) changed = true;
            }
        }
    }

    private Map<UUID, Entry> load() {
        var restored = new HashMap<UUID, Entry>();
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return restored;
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            var data = NbtIo.readCompressed(input, NbtAccounter.create(16L << 20));
            if (data.getInt("format") != 1 || !data.contains("entries", Tag.TAG_COMPOUND)) {
                throw new IOException("无法识别 Lua 索引格式");
            }
            var keys = data.getCompound("entries");
            for (var id : keys.getAllKeys()) {
                var value = keys.getCompound(id);
                if (value.getString("path").isBlank()) throw new IOException("Lua 索引缺少文件入口");
                restored.put(UUID.fromString(id), new Entry(value.getString("path"), value.getString("pack")));
            }
            return restored;
        } catch (IOException error) {
            throw new UncheckedIOException("无法读取 Lua 索引 " + file, error);
        }
    }

    @Override public synchronized void saveOnRelease() {
        if (!changed) return;
        var data = new CompoundTag();
        var keys = new CompoundTag();
        entries.forEach((key, entry) -> {
            var value = new CompoundTag();
            value.putString("path", entry.path());
            value.putString("pack", entry.pack());
            keys.put(key.toString(), value);
        });
        data.putInt("format", 1);
        data.put("entries", keys);
        try {
            Files.createDirectories(file.getParent());
            IOUtilities.writeNbtCompressed(data, file);
            changed = false;
        } catch (IOException failure) {
            throw new UncheckedIOException("无法保存 Lua 索引 " + file, failure);
        }
    }

    @Override public void init(DataObject data) {}
    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
}
