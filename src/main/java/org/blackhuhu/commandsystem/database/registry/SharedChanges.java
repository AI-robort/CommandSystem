package org.blackhuhu.commandsystem.database.registry;

import org.blackhuhu.commandsystem.api.database.cache.BakeFunction;
import org.blackhuhu.commandsystem.api.database.cache.BakePort;
import org.blackhuhu.commandsystem.api.database.cache.RegisteredBake;
import org.blackhuhu.commandsystem.api.database.storage.StorageChanges;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatchService;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;
import org.blackhuhu.commandsystem.backend.BackendRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.bake.BakeBackendImpl;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.jetbrains.annotations.ApiStatus;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** 一条完整存储路径的公共通知，生命周期与本端注册表一致。 */
@ApiStatus.Internal
public final class SharedChanges implements StorageChanges {
    private final DatabaseRegistryImpl registry;
    private final List<String> path;
    private final Supplier<FileWatchService> watcher;
    private final ChangeSignal readers = new ChangeSignal();
    private volatile DirtyMarkTransfer files = new DirtyMarkTransfer(this::fileChanged);
    private volatile boolean resources;

    SharedChanges(DatabaseRegistryImpl registry, List<String> path, Supplier<FileWatchService> watcher) {
        this.registry = registry;
        this.path = path;
        this.watcher = watcher;
    }

    public ChangeSignal readers() { return readers; }
    boolean usesResources() { return resources; }
    void close() { files = null; }

    @Override public void markDirty() { registry.changed(path); }
    @Override public void watch(DirtyMarkTransfer reader) { readers.watch(Objects.requireNonNull(reader)); }
    @Override public void watchResources() { resources = true; }

    /** 仅订阅指定资源来源，避免重载时把同一存储下的本地文件一并置脏。 */
    public void watchResource(List<String> source, DirtyMarkTransfer reader) {
        var dependency = registry.changes(source);
        dependency.watchResources();
        dependency.watch(reader);
    }

    @Override public void watchFile(Path file) {
        var mark = files;
        if (mark == null) throw new IllegalStateException("本端存储已关闭");
        try {
            watcher.get().watch(file, mark);
        } catch (IOException failure) {
            throw new UncheckedIOException("监听公共文件失败 " + file, failure);
        }
    }

    private void fileChanged() {
        var mark = files;
        if (mark != null && mark.markClean()) markDirty();
    }

    @Override public CompletionStage<DataObject> readBaked(String key) {
        return readBaked(key, null);
    }

    @Override public CompletionStage<DataObject> readBaked(String key, DirtyMarkTransfer dirty) {
        if (key == null || key.isBlank()) return IssuedHandle.failure("INVALID_ARGUMENT");
        if (files == null) return IssuedHandle.failure("UNAVAILABLE");
        try {
            var storage = registry.storages().get(path);
            var bake = storage == null ? null : storage.bakes().get(key);
            if (!(bake instanceof RegisteredBake registered)) return IssuedHandle.failure("UNKNOWN_BAKE");
            return BackendRegistryImpl.baking(registry).readBaked(registered, dirty);
        } catch (IllegalStateException stopped) {
            return IssuedHandle.failure("UNAVAILABLE");
        }
    }

    @Override public void watchBake(BakePort port, Path source, Path product, BakeFunction generate, Path... dependencies) {
        watchBake(port, source, product, () -> true, generate, dependencies);
    }

    @Override public void watchBake(BakePort port, Path source, Path product, BooleanSupplier valid,
                                    BakeFunction generate, Path... dependencies) {
        if (!(port instanceof BakeBackendImpl backend)) throw new IllegalArgumentException("请使用所属管理器传入的烘焙端口");
        backend.watch(this, source, product, valid, generate, dependencies);
    }
}
