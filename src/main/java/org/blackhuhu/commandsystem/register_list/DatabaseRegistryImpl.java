package org.blackhuhu.commandsystem.register_list;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.database.handle.CrossSideHandle;
import org.blackhuhu.commandsystem.api.database.handle.DataHandleProvider;
import org.blackhuhu.commandsystem.api.database.registry.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.database.account.Binding;
import org.blackhuhu.commandsystem.database.cache.BakeQueue;
import org.blackhuhu.commandsystem.database.handle.HandleIssuer;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.util.Side;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** 逻辑端私有的声明索引。账号管理方负责选表，实际实例仅由数据表持有。 */
public final class DatabaseRegistryImpl implements DatabaseRegistry {
    private final Map<String, DatabaseRegister.Factory> factories = new ConcurrentHashMap<>();
    private final Map<String, DatabaseRegister.Handle> handles = new ConcurrentHashMap<>();
    private final Supplier<Binding> localPlayer;
    private final CrossSideHandle remote;
    private final HandleIssuer issuer;

    public DatabaseRegistryImpl(Side side, Supplier<Binding> localPlayer, CrossSideHandle remote, BakeQueue queue) {
        this.localPlayer = localPlayer;
        this.remote = remote;
        this.issuer = new HandleIssuer(queue);
        DatabaseRegister.FACTORIES.install(side, factories);
        DatabaseRegister.HANDLES.install(side, handles);
    }

    @Override public void registerFactory(String key, Supplier<? extends DataStorage> factory) {
        if (key.isBlank()) throw new IllegalArgumentException("存储键为空");
        factories.put(key, new DatabaseRegister.Factory(DataStorage.class, Objects.requireNonNull(factory)));
    }

    @Override public void registerHandle(String key, DataHandleProvider provider) {
        if (key.isBlank()) throw new IllegalArgumentException("句柄键为空");
        handles.put(key, new DatabaseRegister.Handle(Objects.requireNonNull(provider), null, false));
    }

    public Class<? extends DataStorage> storageType(String key) {
        var factory = factories.get(key);
        return factory == null ? null : factory.type();
    }

    @Override public CompletionStage<DataStorage> get(String key) {
        var factory = key == null ? null : factories.get(key);
        if (factory == null) return CompletableFuture.failedFuture(new NoSuchElementException(key));
        return CompletableFuture.supplyAsync(() -> Objects.requireNonNull(factory.create().get(), "存储工厂返回 null"));
    }

    @Override public DataHandle call(String key, DataObject data) {
        return issue(localPlayer.get(), key, data);
    }

    public DataHandle issue(Binding binding, String key, DataObject data) {
        return issue(binding, key, data, false);
    }

    public DataHandle issue(Binding binding, String key, DataObject data, boolean remoteRequest) {
        if (binding == null || !binding.valid()) return IssuedHandle.rejected("NO_BINDING");
        var entry = key == null ? null : handles.get(key);
        if (entry == null) return IssuedHandle.rejected("NO_HANDLE");
        if (remoteRequest && entry.localOnly()) return IssuedHandle.rejected("DENIED");
        return issuer.issue(binding, key, data, entry.provider(), entry.bake());
    }

    public List<String> bakeKeys() {
        return handles.entrySet().stream().filter(item -> item.getValue().bake() != null)
                .map(Map.Entry::getKey).toList();
    }

    @Override public CrossSideHandle remote() {
        if (remote == null) throw new UnsupportedOperationException("只有客户端提供跨端入口");
        return remote;
    }
}
