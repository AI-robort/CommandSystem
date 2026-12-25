package org.blackhuhu.commandsystem.subsystem.control_pack;

import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.FileModuleRegister;
import org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** 选择器只读入口。目录和详情只查公共索引，current 只读原签发身份已有的选择。 */
@Version("1.0")
@RegisterDataHandle(ControlPack.KEY)
public final class ControlPackHandle {
    private volatile long serial;
    private DirtyMarkTransfer.Link preview;

    private ControlPackHandle() {}

    public static DataHandle getHandle(DataTable table, DataObject request) {
        if (request != null) return table.handle(Map.of());
        var storage = table.bridges(FileModuleRegister.ROOT, DataStorage.class).child(ControlPack.KEY, ControlPack.class);
        var reader = new ControlPackHandle();
        return table.handle(Map.of(
                "list", storage.watch(ControlPackHandle::list, () -> true),
                "detail", storage.wrap(reader::detail, () -> true, data -> key(data) != null),
                "current", storage.watch(ControlPackHandle::current, () -> true)));
    }

    private static String key(DataObject data) {
        if (data == null || data.values().size() != 1) return null;
        var value = data.get("key").filter(v -> !v.current().isNull()).map(v -> v.toJava(Object.class)).orElse(null);
        if (!(value instanceof String key)) return null;
        int split = key.indexOf('#');
        if (split <= 0 || split != key.length() - 37 || !key.equals(key.strip())) return null;
        try {
            String uuid = key.substring(split + 1);
            return java.util.UUID.fromString(uuid).toString().equalsIgnoreCase(uuid)
                    ? key.substring(0, split + 1) + uuid.toLowerCase(java.util.Locale.ROOT) : null;
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private static CompletionStage<DataObject> list(ControlPack storage, DataTable table, DirtyMarkTransfer dirty) {
        return CompletableFuture.supplyAsync(() -> {
            var scan = storage.snapshot();
            if (scan == null) return IssuedHandle.error("BUILD_UNAVAILABLE");
            var items = scan.listings(dirty).stream().map(PackSummary::data).toList();
            return BuiltinCodecs.fromMap(DataObjectTypeRegister.shared(), Map.of("packs", items));
        }, Thread::startVirtualThread);
    }

    private synchronized DirtyMarkTransfer.Link subscribe(DirtyMarkTransfer dirty) {
        long ticket = ++serial;
        preview = new DirtyMarkTransfer.Link(dirty, () -> serial == ticket);
        preview.activate();
        return preview;
    }

    private CompletionStage<DataObject> detail(ControlPack storage, DataTable table, DataObject input,
                                                DirtyMarkTransfer dirty) {
        var subscription = subscribe(dirty);
        String key = key(input);
        return CompletableFuture.supplyAsync(() -> {
            var scan = storage.snapshot();
            if (scan == null) return IssuedHandle.error("BUILD_UNAVAILABLE");
            var choice = scan.get(key);
            if (choice == null || choice.summary == null) return IssuedHandle.error("PACK_NOT_FOUND");
            choice.watch(subscription.source());
            var answer = choice.summary.detail(choice.pack);
            return choice.live() && subscription.live() ? answer : IssuedHandle.error("REAPPLY");
        }, Thread::startVirtualThread);
    }

    private static CompletionStage<DataObject> current(ControlPack storage, DataTable table, DirtyMarkTransfer dirty) {
        return table.getDataNode(ControlPack.KEY).thenApply(node -> {
            String key = ControlPack.selected(node);
            var answer = new org.blackhuhu.commandsystem.util.data_object.DataObject();
            if (key != null) answer.put(ControlPack.SELECTION, key);
            return answer;
        });
    }
}
