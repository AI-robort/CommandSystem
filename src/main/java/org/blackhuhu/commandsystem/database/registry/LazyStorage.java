package org.blackhuhu.commandsystem.database.registry;

import net.neoforged.fml.loading.FMLPaths;
import org.blackhuhu.commandsystem.api.database.cache.BakeFunction;
import org.blackhuhu.commandsystem.api.database.cache.BakePort;
import org.blackhuhu.commandsystem.api.database.cache.RegisteredBake;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.registry.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.registry.DatabaseRegistry.Bridge;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.subsystem.file_save.Config;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.module.ModuleHandle;
import org.blackhuhu.commandsystem.database.file.build;
import org.blackhuhu.commandsystem.register_list.FileCodecRegister;
import org.blackhuhu.commandsystem.register_list.StorageDeclaration;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.invoke.MethodHandle;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

/** 本端每条完整路径一个句柄。各入口只捕获句柄，不捕获实例、账号、写入头或端口。 */
final class LazyStorage implements DatabaseRegistry.Storage {
    private final ModuleHandle<? extends DataStorage> module;
    private final RegisteredChildren children;
    private final Map<String, BakeFunction> bakes;
    private final Map<String, Config> defaults;
    private final Map<String, Bridge> bridges;
    private boolean used;
    private volatile boolean closed;

    LazyStorage(StorageDeclaration declaration, RegisteredChildren children) {
        this.children = children;
        module = new ModuleHandle<>(declaration.type());
        module.init(children.initData());
        bakes = entries(declaration.bakes(), BoundBake::new);
        defaults = entries(declaration.defaults(), method -> writer -> run(method, Objects.requireNonNull(writer)));
        bridges = entries(declaration.bridges(), RegisteredBridge::new);
    }

    private static <D, T> Map<String, T> entries(Map<String, D> methods, Function<D, T> wrap) {
        var result = new LinkedHashMap<String, T>();
        methods.forEach((key, method) -> result.put(key, wrap.apply(method)));
        return Collections.unmodifiableMap(result);
    }

    @Override public Class<? extends DataStorage> type() { return module.type(); }
    @Override public Map<String, BakeFunction> bakes() { return bakes; }
    @Override public Map<String, Config> defaultFiles() { return defaults; }
    @Override public Map<String, Bridge> bridges() { return bridges; }

    @Override public <T> List<T> children(Class<T> type, Class<?>... required) {
        requireOpen();
        return children.children(type, required);
    }

    @Override public DataStorage get() {
        if (!acquire()) throw new IllegalStateException("存储已关闭 " + type().getName());
        synchronized (module) {
            requireOpen();
            return module.get();
        }
    }

    private synchronized boolean acquire() {
        if (closed) return false;
        used = true;
        return true;
    }

    synchronized boolean retireUnused() {
        if (used) return false;
        closed = true;
        return true;
    }

    private void requireOpen() {
        if (closed) throw new IllegalStateException("存储已关闭 " + type().getName());
    }

    private Object run(MethodHandle method, Object argument) {
        // 两类同步入口在方法返回时即解除占用，不等待端口提交的后台工作。
        return invoke(storage -> {
            try {
                return CompletableFuture.completedFuture(method.invoke(storage, argument));
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable failure) {
                throw new IllegalStateException("执行存储方法失败 " + type().getName(), failure);
            }
        }).toCompletableFuture().join();
    }

    /** 固定路径直接取自声明。查询注解方法的目标不会提前构造存储。 */
    private final class BoundBake implements RegisteredBake {
        private final StorageDeclaration.Baking entry;
        private final boolean contract;

        BoundBake(StorageDeclaration.Baking entry) {
            this.entry = entry;
            contract = entry.product() == null;
        }

        private BakeFunction target() { return (BakeFunction) get(); }
        @Override public List<Path> getSources() { return contract ? target().getSources() : List.of(); }
        @Override public Optional<Path> getTarget() {
            requireOpen();
            if (entry.product() != null)
                return Optional.of(build.BAKE.resolve(FMLPaths.CONFIGDIR.get()).resolve(entry.product()));
            return target().getTarget();
        }
        @Override public boolean isValid() { return !contract || target().isValid(); }
        @Override public DataFileReader.Reader reader(Path product) {
            requireOpen();
            return contract ? FileCodecRegister.productReader(product, children.side())
                    : entry.codecs().reader().apply(children.side());
        }
        @Override public boolean canWrite() {
            requireOpen();
            return contract || entry.codecs().writer().apply(children.side()) != null;
        }
        @Override public void bake(BakePort port) {
            Objects.requireNonNull(port);
            if (contract) {
                target().bake(port);
                return;
            }
            var path = getTarget().orElseThrow();
            var writer = entry.codecs().writer().apply(children.side());
            if (writer == null) throw new IllegalStateException("NO_WRITER " + path);
            // 后端已锁定并备份成品。只有成功的数据才交给本端写入器，异常交回后端回滚。
            var value = (DataObject) run(entry.method(), port);
            if (value == null || value.get("errorCode").isPresent())
                throw new IllegalStateException("烘焙方法没有返回有效成品 " + path);
            try {
                writer.write(path, value);
            } catch (IOException failure) {
                throw new UncheckedIOException("烘焙成品写入失败 " + path, failure);
            }
        }
    }

    private final class RegisteredBridge implements Bridge {
        private final StorageDeclaration.Bridge declaration;

        RegisteredBridge(StorageDeclaration.Bridge declaration) {
            this.declaration = declaration;
        }

        @Override public boolean needsDirtyMark() { return declaration.needsDirtyMark(); }

        @Override public CompletionStage<DataObject> call(DataTable table, DataObject data, DirtyMarkTransfer mark) {
            Objects.requireNonNull(table, "table");
            if (needsDirtyMark()) Objects.requireNonNull(mark, "dirty");
            return invoke(storage -> {
                try {
                    @SuppressWarnings("unchecked")
                    var result = (CompletionStage<DataObject>) declaration.method().invoke(storage, table, data, mark);
                    return Objects.requireNonNull(result, "数据桥未返回异步结果");
                } catch (RuntimeException | Error e) {
                    throw e;
                } catch (Throwable failure) {
                    return CompletableFuture.failedFuture(failure);
                }
            });
        }
    }

    private <R> CompletionStage<R> invoke(Function<DataStorage, CompletionStage<R>> action) {
        if (!acquire()) return CompletableFuture.failedFuture(new IllegalStateException("存储已关闭 " + type().getName()));
        var result = module.invoke(storage -> {
            requireOpen();
            return action.apply(storage);
        });
        // 清理只跟随真实方法完成。取消外部等待不能取消这里的回调。
        result.whenComplete((ignored, error) -> {
            if (closed) release();
        });
        return result.toCompletableFuture().minimalCompletionStage();
    }

    void close() {
        closed = true;
        release();
    }

    private void release() {
        try {
            module.release();
        } catch (RuntimeException failure) {
            System.getLogger(LazyStorage.class.getName()).log(System.Logger.Level.WARNING,
                    "关闭数据库存储失败 " + type().getName(), failure);
        }
    }
}
