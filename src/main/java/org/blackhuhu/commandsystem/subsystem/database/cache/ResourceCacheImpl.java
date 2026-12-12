package org.blackhuhu.commandsystem.subsystem.database.cache;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** 账号只持有已授权的读入口。工作队列、已发布版本和磁盘归本逻辑端数据库主表。 */
@Version("1.0.0")
@RegisterDatabase(key = ResourceCache.KEY, side = Side.COMMON)
public final class ResourceCacheImpl implements ResourceCache {
    private final ResourceCacheImpl owner;
    private final ResourceCacheRuntime runtime;
    private final BooleanSupplier valid;
    private final UUID player;

    public ResourceCacheImpl() { this(null, null, () -> false, null); }

    private ResourceCacheImpl(ResourceCacheImpl owner, ResourceCacheRuntime runtime, BooleanSupplier valid, UUID player) {
        this.owner = owner;
        this.runtime = runtime;
        this.valid = valid;
        this.player = player;
    }

    public ResourceCacheImpl scoped(ResourceCacheImpl previous, ResourceCacheRuntime runtime,
                                    BooleanSupplier valid, UUID player) {
        if (runtime == null) throw new IllegalStateException("数据库尚未装配资源缓存");
        if (previous != null && previous.owner == this) return previous;
        return new ResourceCacheImpl(this, runtime, valid, player);
    }

    @Override
    public <T> Optional<Published<T>> current(Key key, Class<T> type, DirtyMarkTransfer dirty) {
        if (runtime == null || !runtime.active()) throw new IllegalStateException("资源缓存已关闭或尚未绑定");
        if (!valid.getAsBoolean()) return Optional.empty();
        return runtime.current(key, type, dirty, player, valid);
    }

    @Override
    public <T> Optional<T> get(Key key, Artifact expected, Class<T> type) {
        Objects.requireNonNull(expected);
        return current(key, type, null).filter(item -> expected.equals(item.artifact())).map(Published::value);
    }

    @Override public void init(DataObject data) {}
    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
    @Override public void saveOnRelease() {}
}
