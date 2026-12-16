package org.blackhuhu.commandsystem.subsystem.database;

import net.neoforged.neoforge.common.util.Lazy;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.FileRoot;
import org.blackhuhu.commandsystem.api.database.FileSource;
import org.blackhuhu.commandsystem.api.database.RegistrationPath;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.database.command_system.CacheFiles;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.auto_register.command_system.CacheFilesImpl;
import org.blackhuhu.commandsystem.auto_register.command_system.CommandSystemImpl;
import org.blackhuhu.commandsystem.subsystem.database.cache.CacheImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_source.BuildDocument;
import org.blackhuhu.commandsystem.subsystem.database.file_source.FileDatabase;
import org.blackhuhu.commandsystem.subsystem.database.file_source.RootFiles;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl.prefix;

/** 共享胜出声明，每个访问入口只持有自己原有的数据库授权。 */
public class FileSystemModule implements CommandSystemFiles {
    static final class Registry {
        final Map<String, Lazy<Class<? extends Module>>> sources = new ConcurrentHashMap<>();
        final Map<String, FileMethods> children = new ConcurrentHashMap<>();
        final Map<String, String> diskRoots = new ConcurrentHashMap<>();
        final Set<RegistrationPath> directories = new LinkedHashSet<>();
        Supplier<Class<? extends Module>> implementation;
        Supplier<Class<? extends Module>> cache;
        volatile DataObject initial;
        volatile BuildDocument projectBuild;

        Class<? extends FileSystemModule> implementationType() {
            return implementation == null ? CommandSystemImpl.class : implementation.get().asSubclass(FileSystemModule.class);
        }

        CacheFiles persistence(Path directory) {
            if (cache == null) return new CacheFilesImpl(directory);
            var module = (CacheFiles) RegistrationFactory.factory(cache.get()).get();
            module.init(initial.toBuilder().set("directory", directory).build());
            return module;
        }
    }

    /** 从当前绑定取得文件模块，不能缓存到其他账号。 */
    public static CommandSystemFiles filesOf(DatabaseRegistry database) {
        return database.get(KEY, CommandSystemFiles.class).orElseThrow();
    }

    private DatabaseRegistryImpl database;
    private Registry registry;

    final FileSystemModule bind(DatabaseRegistryImpl db, Registry declarations) {
        database = db;
        registry = declarations;
        return this;
    }

    @Override public void init(DataObject data) {
        database.checkOwner();
        // 手工装配的宿主未扫描模组时，仍由内置文件项提供同一份缓存目录声明。
        if (registry.cache == null) registry.directories.add(CacheFilesImpl.ROOT);
        DatabasePaths.initialize(registry.directories);
        var build = registry.sources.get(Build.KEY);
        if (build != null) {
            registry.projectBuild = BuildDocument.project(build.get().asSubclass(BuildDocument.class),
                    data, registry.projectBuild);
        }
        registry.initial = Objects.requireNonNull(data);
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... also) {
        database.checkAccess();
        return database.matchesEntry(registry.sources, key, type, also);
    }

    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... also) {
        if (!has(key, type, also)) return Optional.empty();
        // 项目根的生命周期独立于账号存储。未选包、未建号的宿主也能完成初始化。
        if (Build.KEY.equals(key)) return Optional.ofNullable(type.cast(registry.projectBuild));
        return database.load(key, type);
    }

    @Override public boolean release(String key) {
        database.checkAccess();
        return !Build.KEY.equals(key) && registry.sources.containsKey(key) && database.releaseEntry(key);
    }

    @Override public void saveOnRelease() {
        database.checkAccess();
        // 数据库关闭时统一按占用情况释放同一绑定的存储句柄。
    }

    @Override public FileRoot fileRoot(String source) {
        if (!registry.diskRoots.containsKey(source)
                && !(ControlPack.KEY.equals(source) && has(source, ControlPack.class))) {
            throw new IllegalArgumentException("未知的文件根 " + source);
        }
        Supplier<RootFiles> selected = database.selectedRoot(database.storage(true), source);
        return new FileRoot() {
            @Override public boolean available() { return selected.get().available(); }
            @Override public Stamp stamp() { return selected.get().stamp(); }
            @Override public CompletionStage<List<String>> files() {
                RootFiles current = selected.get();
                return CompletableFuture.supplyAsync(() -> {
                    var result = current.listFiles();
                    if (current != selected.get()) throw new SecurityException("枚举时文件根已切换");
                    return result;
                }, task -> Thread.ofVirtual().name("database-file-list").start(task));
            }
        };
    }

    @FunctionalInterface
    private interface FileOperation<R> {
        CompletionStage<R> apply(StorageSlot slot, FileSource source, String path, RootFiles root);
    }

    @FunctionalInterface
    private interface FileConversion<S, T> {
        T apply(StorageSlot slot, Module instance, CacheImpl cache, RootFiles root, S input);
    }

    /** 处理方法与原文读取共用相同的授权、监听和模块句柄。 */
    final CompletionStage<DataObject> process(String key, DirtyMarkTransfer dirty, DatabaseRegistryImpl.Getter getter) {
        var processor = getter.processor();
        if (!processor.bake()) {
            return file(key, getter.key(), dirty, (slot, source, internal, root) -> source.readFile(internal, dirty),
                    (slot, instance, cache, root, input) -> slot.process(processor, instance, cache, root, input), database::valid);
        }
        return file(key, getter.key(), dirty, (slot, source, internal, root) ->
                source.bakeFile(internal, slot.baker(processor, root), dirty));
    }

    @Override public CompletionStage<Snapshot> readFile(String key, DirtyMarkTransfer dirty) {
        return readSource(key, dirty, database::valid);
    }

    final CompletionStage<Snapshot> readSource(String key, DirtyMarkTransfer dirty, BooleanSupplier bound) {
        return file(key, null, dirty, (slot, source, internal, root) -> {
            if (!bound.getAsBoolean()) throw new SecurityException("文件根已切换");
            return source.readFile(internal, dirty);
        }, (slot, instance, cache, root, value) -> value, bound);
    }

    @Override public <T> CompletionStage<T> bakeFile(String key, Cache.Baker<Snapshot, T> baker, DirtyMarkTransfer dirty) {
        if (baker == null) return CompletableFuture.failedFuture(new NullPointerException("烘焙器不能为空"));
        return file(key, null, dirty, (slot, source, internal, root) ->
                source.bakeFile(internal, baker, dirty));
    }

    private <T> CompletionStage<T> file(String key, String processor, DirtyMarkTransfer dirty, FileOperation<T> operation) {
        return file(key, processor, dirty, operation, (slot, instance, cache, root, value) -> value, database::valid);
    }

    private <S, T> CompletionStage<T> file(String key, String processor, DirtyMarkTransfer dirty,
                                           FileOperation<S> operation, FileConversion<S, T> convert,
                                           BooleanSupplier bound) {
        try {
            database.checkAccess();
            String module = prefix(key);
            var declaration = registry.sources.get(module);
            if (declaration == null || !FileSource.class.isAssignableFrom(declaration.get()))
                throw new IllegalArgumentException("未知文件来源 " + module);
            String internal = key.substring(module.length() + 1);
            var store = database.storage(true);
            CacheImpl cache = store.cache;
            RootFiles root = store.root(module);
            BooleanSupplier current = () -> bound.getAsBoolean() && store.cache == cache && !cache.isClosed()
                    && (root == null || root.live());
            // 取消外层等待不能中断共享加载或提前释放句柄，也不能记成一次成功交付。
            var delivery = new CompletableFuture<T>();
            StorageSlot slot = database.slot(store, module);
            slot.invoke(cache, current, instance -> {
                FileSource target = instance instanceof FileDatabase rooted ? rooted.bound(root) : (FileSource) instance;
                return store.files.read(key, processor, dirty, current, target, delivery::isCancelled,
                        () -> operation.apply(slot, target, internal, root),
                        input -> convert.apply(slot, instance, cache, root, input));
            })
                    .whenComplete((value, failure) -> {
                        if (failure == null) delivery.complete(value);
                        else delivery.completeExceptionally(failure);
                    });
            return delivery;
        } catch (RuntimeException failure) {
            return CompletableFuture.failedFuture(failure);
        }
    }

    @Override public void unwatchFile(String key, DirtyMarkTransfer dirty) {
        prefix(key);
        var store = database.storage(false);
        if (store != null && dirty != null) store.files.unwatch(key, dirty, database::valid);
    }

    @Override public boolean markCleanIfCurrent(DirtyMarkTransfer dirty) {
        Objects.requireNonNull(dirty);
        var store = database.storage(false);
        return store != null && store.files.confirm(dirty);
    }
}
