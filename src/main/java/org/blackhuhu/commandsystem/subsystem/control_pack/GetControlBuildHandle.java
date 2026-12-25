package org.blackhuhu.commandsystem.subsystem.control_pack;

import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.bridge.GuardedBridge;
import org.blackhuhu.commandsystem.database.file_web.FileWebStorage;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.register_list.FileModuleRegister;
import org.blackhuhu.commandsystem.subsystem.file_save.defaults.BuildFiles;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;

/** 只绑定功能键。每次 read 都使用此句柄原来的授权和当前账号的选择。 */
@Version("1.0")
@RegisterDataHandle(value = "get_control_build", localOnly = true)
public final class GetControlBuildHandle {
    private final AccountTable issuer;
    private final String feature;
    private GuardedBridge<?> graph;
    private DirtyMarkTransfer.Link subscription;
    private volatile long serial;

    private GetControlBuildHandle(AccountTable issuer, String feature) {
        this.issuer = issuer;
        this.feature = feature;
    }

    public static DataHandle getHandle(DataTable table, DataObject input) {
        if (!(table instanceof AccountTable issuer)) return table.handle(Map.of());
        String key = null;
        if (input != null) {
            var value = input.get("key").filter(field -> !field.current().isNull())
                    .map(field -> field.toJava(Object.class)).orElse(null);
            if (input.values().size() != 1 || !(value instanceof String raw)) return table.handle(Map.of());
            key = raw.startsWith(":") ? raw.substring(1) : raw;
            if (key.isBlank() || !key.equals(key.strip()) || key.indexOf('\0') >= 0 || key.contains(":")
                    || key.contains("/") || key.contains("\\") || key.equals(".") || key.equals(".."))
                return table.handle(Map.of());
        }
        if (issuer.publicOnly()) return issuer.emptyRead();
        var request = new GetControlBuildHandle(issuer, key);
        var module = table.bridges(FileModuleRegister.ROOT, DataStorage.class).child(ControlPack.KEY, ControlPack.class);
        return table.handle(Map.of("read", module.watch(request::read, () -> true)));
    }

    private CompletionStage<DataObject> read(ControlPack storage, DataTable active, DirtyMarkTransfer dirty) {
        var branch = ((AccountTable) active).access();
        var selection = issuer.watch(FileModuleRegister.path(ControlPack.KEY), dirty);
        long version = selection.version();
        BooleanSupplier access = () -> branch.getAsBoolean() && selection.version() == version;
        long ticket = begin();
        return active.getDataNode(ControlPack.KEY).thenCompose(node -> {
            String key = ControlPack.selected(node);
            if (key == null) return CompletableFuture.completedStage(new org.blackhuhu.commandsystem.util.data_object.DataObject());
            return CompletableFuture.supplyAsync(() -> lookup(storage, key, access, dirty, ticket), Thread::startVirtualThread);
        });
    }

    private DataObject lookup(ControlPack storage, String key, BooleanSupplier access, DirtyMarkTransfer dirty, long ticket) {
        if (!access.getAsBoolean()) return IssuedHandle.error("REAPPLY");
        var scan = storage.snapshot();
        if (scan == null) return IssuedHandle.error("BUILD_UNAVAILABLE");
        var chosen = scan.get(key);
        if (chosen == null) return IssuedHandle.error("PACK_NOT_FOUND");
        if (!chosen.live()) return IssuedHandle.error("REAPPLY");
        var listener = new DirtyMarkTransfer.Link(dirty, () -> serial == ticket && access.getAsBoolean());
        chosen.watch(listener.source());
        var pack = chosen.pack;
        var section = pack.section(storage.side());
        if (feature == null) {
            var copy = section == null ? new org.blackhuhu.commandsystem.util.data_object.DataObject() : section.copy();
            if (!chosen.live() || !access.getAsBoolean()) return IssuedHandle.error("REAPPLY");
            attach(ticket, null, listener);
            return copy;
        }
        var field = section == null ? null : section.get(feature).orElse(null);
        if (field == null) return IssuedHandle.error("FEATURE_NOT_FOUND");
        if (field.current().isNull() || !(field.toJava(Object.class) instanceof String path) || !BuildFiles.relativeFile(path))
            return IssuedHandle.error("INVALID_PATH");
        try {
            var web = FileWebStorage.inPack(issuer, storage.builds(), pack.source(), path, access);
            DataObject result;
            GuardedBridge<?> dependency = null;
            if (web == null) {
                result = pack.source().read(path, listener.source());
            } else {
                var answer = web.get("read", null).toCompletableFuture().join();
                if (!access.getAsBoolean() || !chosen.live()) return IssuedHandle.error("REAPPLY");
                if (IssuedHandle.failed(answer)) return answer;
                if (!(web.getBridges().get("read") instanceof GuardedBridge<?> read) || !read.authorized())
                    return IssuedHandle.error("REAPPLY");
                dependency = read;
                var handle = answer.get(FileWebHandle.ROOT).orElseThrow().toJava(FileWebHandle.class);
                result = new org.blackhuhu.commandsystem.util.data_object.DataObject().withLocal(FileWebHandle.ROOT, handle.root());
            }
            if (!chosen.live() || !access.getAsBoolean()) return IssuedHandle.error("REAPPLY");
            attach(ticket, dependency, listener);
            return result;
        } catch (IllegalArgumentException | SecurityException invalid) {
            return IssuedHandle.error("INVALID_PATH");
        } catch (IOException failure) {
            return IssuedHandle.error("READ_FAILED");
        } catch (IllegalStateException expired) {
            return IssuedHandle.error("REAPPLY");
        }
    }

    /** 只允许最后一次启动的读取安装订阅，断开旧图后它的迟到回调不能污染新标记。 */
    private synchronized long begin() {
        ++serial;
        if (graph != null) graph.onDirty(null);
        graph = null;
        subscription = null;
        return serial;
    }

    private synchronized void attach(long ticket, GuardedBridge<?> next, DirtyMarkTransfer.Link listener) {
        if (serial != ticket) return;
        subscription = listener;
        graph = next;
        if (graph != null) graph.onDirty(subscription.source()::markDirty);
        subscription.activate();
    }
}
