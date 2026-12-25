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
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;

/** 先选定整包来源。custom 只读包内文件，内置包只读资源，本端无此包时客户端才读取远端快照。 */
@Version("1.0")
@RegisterDataHandle(value = "get_control_build", localOnly = true)
public final class GetControlBuildHandle {
    private final AccountTable issuer;
    private final String feature;
    private GuardedBridge<?> graph;
    private DirtyMarkTransfer.Link subscription;
    // 与本次签发同寿命，保活远端镜像桥。切回本地时解除。
    private ClientPacks.Entry remote;
    private volatile long serial;

    private GetControlBuildHandle(AccountTable issuer, String feature) {
        this.issuer = issuer;
        this.feature = feature;
    }

    static String feature(DataObject input) {
        var value = input.get("key").filter(field -> !field.current().isNull())
                .map(field -> field.toJava(Object.class)).orElse(null);
        if (!(value instanceof String raw)) return null;
        String key = raw.startsWith(":") ? raw.substring(1) : raw;
        if (key.isBlank() || !key.equals(key.strip()) || key.indexOf('\0') >= 0 || key.contains(":")
                || key.contains("/") || key.contains("\\") || key.equals(".") || key.equals("..")) return null;
        return key;
    }

    public static DataHandle getHandle(DataTable table, DataObject input) {
        if (!(table instanceof AccountTable issuer)) return table.handle(Map.of());
        String key = input == null ? null : feature(input);
        if (input != null && (key == null || input.values().size() != 1)) return table.handle(Map.of());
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
            var client = storage.side() == Side.CLIENT && feature != null && !node.isSystem()
                    ? node.local(ControlPack.REMOTE).orElseThrow().toJava(ClientPacks.class) : null;
            return CompletableFuture.supplyAsync(() -> lookup(storage, key, access, dirty, ticket, client, version),
                    Thread::startVirtualThread);
        });
    }

    private DataObject lookup(ControlPack storage, String key, BooleanSupplier access, DirtyMarkTransfer dirty,
                              long ticket, ClientPacks client, long version) {
        if (!access.getAsBoolean()) return IssuedHandle.error("REAPPLY");
        var scan = storage.snapshot();
        if (scan == null) return IssuedHandle.error("BUILD_UNAVAILABLE");
        var chosen = scan.get(key);
        var listener = new DirtyMarkTransfer.Link(dirty, () -> serial == ticket && access.getAsBoolean());
        if (chosen == null) {
            if (client == null) return IssuedHandle.error("PACK_NOT_FOUND");
            storage.watchMissing(key, listener.source());
            return readRemote(client, storage, key, version, access, ticket, listener);
        }
        if (!chosen.live()) return IssuedHandle.error("REAPPLY");
        chosen.watch(listener.source());
        var pack = chosen.pack;
        var section = pack.section(storage.side());
        if (feature == null) {
            var copy = section == null ? new org.blackhuhu.commandsystem.util.data_object.DataObject() : section.copy();
            if (!chosen.live() || !access.getAsBoolean()) return IssuedHandle.error("REAPPLY");
            attach(ticket, null, null, listener);
            return copy;
        }
        var field = section == null ? null : section.get(feature).orElse(null);
        if (field == null) {
            return missing(chosen, access, ticket, listener, "FEATURE_NOT_FOUND");
        }
        if (field.current().isNull() || !(field.toJava(Object.class) instanceof String path) || !BuildFiles.relativeFile(path))
            return IssuedHandle.error("INVALID_PATH");
        try {
            var web = FileWebStorage.inPack(issuer, storage.builds(), pack.source(), path, access);
            var answer = web == null ? pack.source().read(path, listener.source())
                    : web.get("read", null).toCompletableFuture().join();
            if (!access.getAsBoolean() || !chosen.live()) return IssuedHandle.error("REAPPLY");
            if (IssuedHandle.failed(answer)) {
                String code = RemotePackSource.text(answer, "errorCode");
                // 未注册后缀时文件读取器不会检查路径或登记监听。仍要区分文件缺失与格式不支持。
                if (web == null && code.equals("NO_READER") && pack.source() instanceof LocalPackSource local) {
                    var file = local.checked(path);
                    if (java.nio.file.Files.notExists(file)) {
                        issuer.watcher().watch(file, listener.source());
                        if (java.nio.file.Files.isRegularFile(file)) listener.source().markDirty();
                        return missing(chosen, access, ticket, listener, "FILE_NOT_FOUND");
                    }
                }
                if (!code.equals("FILE_NOT_FOUND")) return IssuedHandle.error(code);
                // 失败的文件网不会发布节点。单独保留已访问的本地路径，恢复时优先回到本地。
                if (web != null) {
                    List<?> attempted = answer.get("attempted").orElseThrow().toJava(List.class);
                    String missing = (String) attempted.getLast();
                    if (pack.source() instanceof LocalPackSource local) {
                        for (Object dependency : attempted)
                            issuer.watcher().watch(local.checked((String) dependency), listener.source());
                        if (java.nio.file.Files.isRegularFile(local.checked(missing))) listener.source().markDirty();
                    } else if (pack.source() instanceof ResourcePackSource resource) {
                        resource.watchMissing(missing, listener.source());
                    }
                }
                return missing(chosen, access, ticket, listener, code);
            }
            GuardedBridge<?> dependency = null;
            if (web != null) {
                if (!(web.getBridges().get("read") instanceof GuardedBridge<?> read) || !read.authorized())
                    return IssuedHandle.error("REAPPLY");
                dependency = read;
                var handle = answer.get(FileWebHandle.ROOT).orElseThrow().toJava(FileWebHandle.class);
                answer = new org.blackhuhu.commandsystem.util.data_object.DataObject().withLocal(FileWebHandle.ROOT, handle.root());
            }
            if (!chosen.live() || !access.getAsBoolean()) return IssuedHandle.error("REAPPLY");
            attach(ticket, dependency, null, listener);
            return answer;
        } catch (IllegalArgumentException | SecurityException invalid) {
            return IssuedHandle.error("INVALID_PATH");
        } catch (IOException failure) {
            return IssuedHandle.error("READ_FAILED");
        } catch (IllegalStateException expired) {
            return IssuedHandle.error("REAPPLY");
        }
    }

    private DataObject missing(PackIndex.Choice chosen, BooleanSupplier access, long ticket,
                               DirtyMarkTransfer.Link listener, String code) {
        if (!chosen.live() || !access.getAsBoolean()) return IssuedHandle.error("REAPPLY");
        // 空结果也保留监听。玩家自行放回文件或补全清单后，同一 read 桥可以收到置脏通知。
        attach(ticket, null, null, listener);
        return chosen.pack.source() instanceof LocalPackSource
                ? new org.blackhuhu.commandsystem.util.data_object.DataObject() : IssuedHandle.error(code);
    }

    private DataObject readRemote(ClientPacks client, ControlPack storage, String key, long version,
                                  BooleanSupplier access, long ticket, DirtyMarkTransfer.Link listener) {
        if (!access.getAsBoolean()) return IssuedHandle.error("REAPPLY");
        var entry = client.entry(issuer, key, version, feature, access);
        if (entry == null) return IssuedHandle.error("REAPPLY");
        var result = entry.read(storage, listener.source());
        if (!access.getAsBoolean()) return IssuedHandle.error("REAPPLY");
        attach(ticket, null, entry, listener);
        return result;
    }

    private synchronized long begin() {
        ++serial;
        if (graph != null) graph.onDirty(null);
        graph = null;
        subscription = null;
        return serial;
    }

    private synchronized void attach(long ticket, GuardedBridge<?> next, ClientPacks.Entry entry,
                                     DirtyMarkTransfer.Link listener) {
        if (serial != ticket) return;
        subscription = listener;
        remote = entry;
        graph = next;
        if (graph != null) graph.onDirty(subscription.source()::markDirty);
        subscription.activate();
    }
}
