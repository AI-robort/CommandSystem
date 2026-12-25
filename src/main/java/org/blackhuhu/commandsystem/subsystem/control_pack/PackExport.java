package org.blackhuhu.commandsystem.subsystem.control_pack;

import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.subsystem.control_pack.PackSource;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.database.bridge.GuardedBridge;
import org.blackhuhu.commandsystem.database.file_web.FileWebStorage;
import org.blackhuhu.commandsystem.database.handle.BusinessData;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.codec.SnapshotCodec;

import java.io.IOException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;

/** 每次 control_pack 签发独立持有。摘要请求与后续正文请求复用同一份有效快照。 */
final class PackExport {
    private final AccountTable issuer;
    private final ReentrantLock lock = new ReentrantLock();
    private volatile Export current;

    PackExport(AccountTable issuer) { this.issuer = issuer; }

    static boolean accepts(DataObject input) {
        if (input == null || !Set.of("key", "check").containsAll(input.values().keySet())) return false;
        var check = input.get("check");
        if (check.isPresent() && !Boolean.TRUE.equals(check.get().toJava(Object.class))) return false;
        return GetControlBuildHandle.feature(input) != null;
    }

    CompletionStage<DataObject> read(ControlPack storage, DataTable active, DataObject input, DirtyMarkTransfer dirty) {
        if (storage.side() != Side.SERVER) return IssuedHandle.failure("FORBIDDEN");
        var feature = GetControlBuildHandle.feature(input);
        var access = ((AccountTable) active).access();
        return active.getDataNode(ControlPack.KEY).thenCompose(node -> {
            var key = ControlPack.selected(node);
            if (key == null) return CompletableFuture.completedStage(new org.blackhuhu.commandsystem.util.data_object.DataObject());
            var scope = RemotePackSource.partition(active.getAccount(), key, feature);
            return CompletableFuture.supplyAsync(() -> {
                lock.lock();
                try {
                    return export(storage, key, feature, scope, input.get("check").isPresent(), dirty, access);
                } finally {
                    lock.unlock();
                }
            }, Thread::startVirtualThread);
        });
    }

    private DataObject export(ControlPack storage, String key, String feature, String scope, boolean check,
                              DirtyMarkTransfer reader, BooleanSupplier access) {
        if (!access.getAsBoolean()) return IssuedHandle.error("REAPPLY");
        var scan = storage.snapshot();
        if (scan == null) return IssuedHandle.error("BUILD_UNAVAILABLE");
        var choice = scan.get(key);
        if (choice == null) return IssuedHandle.error("PACK_NOT_FOUND");
        var pack = choice.pack;
        var section = pack.section(Side.CLIENT);
        var field = section == null ? null : section.get(feature).orElse(null);
        if (field == null) return IssuedHandle.error("FEATURE_NOT_FOUND");
        if (field.current().isNull() || !(field.toJava(Object.class) instanceof String path)
                || !RemotePackSource.allowed(path)) return IssuedHandle.error("INVALID_PATH");
        if (current == null || !scope.equals(current.scope) || current.choice != choice || !current.live()) {
            if (current != null && current.graph != null) current.graph.onDirty(null);
            var next = new Export(choice, scope, reader);
            current = next;
            try {
                var source = new Capture(pack);
                var web = FileWebStorage.inPack(issuer, storage.builds(), source, path, access);
                if (web != null) {
                    var response = web.get("read", null).toCompletableFuture().join();
                    if (IssuedHandle.failed(response))
                        return IssuedHandle.error(RemotePackSource.text(response, "errorCode"));
                    next.graph = (GuardedBridge<?>) web.getBridges().get("read");
                    next.graph.onDirty(next.changed::markDirty);
                } else {
                    var data = source.read(path, next.changed);
                    if (IssuedHandle.failed(data)) return IssuedHandle.error(RemotePackSource.text(data, "errorCode"));
                }
                var bytes = RemotePackSource.encode(pack, feature, path, web != null, source.files);
                source.files.clear();
                if (bytes == null || bytes.length > RemotePackSource.maxBytes()) return IssuedHandle.error("SNAPSHOT_TOO_LARGE");
                next.digest = RemotePackSource.digest(bytes);
                next.bytes = bytes;
            } catch (IOException failed) {
                return IssuedHandle.error("READ_FAILED");
            } catch (SecurityException | IllegalArgumentException invalid) {
                return IssuedHandle.error("INVALID_PATH");
            } catch (IllegalStateException stale) {
                return IssuedHandle.error("REAPPLY");
            }
        }
        if (!access.getAsBoolean() || !current.live()) return IssuedHandle.error("REAPPLY");
        var result = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of(
                "digest", current.digest, "cache", scope, "size", (long) current.bytes.length));
        if (!check) result.put("snapshot", current.bytes.clone());
        return result;
    }

    private final class Export {
        final PackIndex.Choice choice;
        final String scope;
        final DirtyMarkTransfer changed;
        GuardedBridge<?> graph;
        String digest;
        byte[] bytes;

        Export(PackIndex.Choice choice, String scope, DirtyMarkTransfer reader) {
            this.choice = choice;
            this.scope = scope;
            changed = new DirtyMarkTransfer(() -> { if (current == this) reader.markDirty(); });
            choice.watch(changed);
        }

        boolean live() {
            return bytes != null && choice.live() && !changed.isDirty()
                    && (graph == null || graph.authorized() && !graph.getDirtyMark().getAsBoolean());
        }
    }

    /** 只沿服务端解析器实际请求的 import 收集文件。快照不携带本地视图、反向边或物理地址。 */
    private static final class Capture implements PackSource {
        final PackSource source;
        final Map<String, DataObject> files = new TreeMap<>();
        final Set<String> privatePaths = new HashSet<>();
        long bytes;

        Capture(PackBuild pack) {
            source = pack.source();
            var server = pack.section(Side.SERVER);
            if (server != null) server.values().values().forEach(value -> {
                if (!value.current().isNull() && value.toJava(Object.class) instanceof String path)
                    privatePaths.add(path.toLowerCase(Locale.ROOT));
            });
            // 两个分区可显式共用同一文件。未在 client 声明的服务端入口即使被 import 也不外发。
            pack.section(Side.CLIENT).values().values().forEach(value -> {
                if (!value.current().isNull() && value.toJava(Object.class) instanceof String path)
                    privatePaths.remove(path.toLowerCase(Locale.ROOT));
            });
        }

        @Override public String address(String path) { return source.address(path); }

        @Override public DataObject read(String path, DirtyMarkTransfer dirty) throws IOException {
            if (!RemotePackSource.allowed(path) || privatePaths.contains(path.toLowerCase(Locale.ROOT)))
                return IssuedHandle.error("FORBIDDEN");
            var data = source.read(path, dirty);
            if (IssuedHandle.failed(data)) return data;
            if (!BusinessData.valid(data, true, ServerAccountManager.Lifecycle::accountId))
                return IssuedHandle.error("UNSUPPORTED_DATA");
            var encoded = SnapshotCodec.encode(data);
            if (encoded == null || (bytes += encoded.length) > RemotePackSource.maxBytes())
                return IssuedHandle.error("SNAPSHOT_TOO_LARGE");
            files.put(path, data.copy());
            return data;
        }
    }
}
