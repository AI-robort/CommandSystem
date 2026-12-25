package org.blackhuhu.commandsystem.subsystem.control_pack;

import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.register_list.FileModuleRegister;
import org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** 浏览只读公开信息，确认时由服务端按真实玩家的原绑定创建新账号。 */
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
        var bridges = new LinkedHashMap<>(Map.of(
                "list", storage.watch(ControlPackHandle::list, () -> true),
                "detail", storage.wrap(reader::detail, () -> true, data -> key(data) != null),
                "current", storage.watch(ControlPackHandle::current, () -> true)));
        if (table instanceof AccountTable issuer && issuer.canRequestBindingChange()) {
            bridges.put("select", storage.wrap(ControlPackHandle::select, () -> true, data -> key(data) != null));
            var export = new PackExport(issuer);
            bridges.put("client", storage.wrap(export::read, () -> true, PackExport::accepts));
        }
        return table.handle(bridges);
    }

    private static String key(DataObject data) {
        if (data == null || data.values().size() != 1) return null;
        var value = data.get("key").filter(v -> !v.current().isNull()).map(v -> v.toJava(Object.class)).orElse(null);
        if (!(value instanceof String key)) return null;
        int split = key.indexOf('#');
        if (split <= 0 || split != key.length() - 37 || !key.equals(key.strip())
                || key.indexOf('/') >= 0 || key.indexOf('\\') >= 0 || key.indexOf('\0') >= 0) return null;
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

    /** 仅成功检查过的清单能生成此凭据，不能从请求字段或客户端回包构造。 */
    @ApiStatus.Internal
    public static final class Approval {
        private final PackIndex.Choice choice;
        private final List<DirtyMarkTransfer> checks;

        private Approval(PackIndex.Choice choice, Map<String, DirtyMarkTransfer> checks) {
            this.choice = choice;
            this.checks = List.copyOf(checks.values());
        }

        public String key() { return choice.pack.key(); }
        public boolean valid() {
            return choice.ready() && checks.stream().noneMatch(DirtyMarkTransfer::isDirty);
        }
    }

    private static CompletionStage<DataObject> select(ControlPack storage, DataTable active, DataObject input) {
        if (storage.side() != Side.SERVER) return IssuedHandle.failure("FORBIDDEN");
        String key = key(input);
        return CompletableFuture.supplyAsync(() -> {
            var scan = storage.snapshot();
            if (scan == null) return IssuedHandle.error("BUILD_UNAVAILABLE");
            var choice = scan.get(key);
            if (choice == null || choice.summary == null) return IssuedHandle.error("PACK_NOT_FOUND");
            if (!choice.summary.selectable()) return IssuedHandle.error("PACK_NOT_SELECTABLE");
            // 只验证服务端自己声明的入口，不接受客户端提供的文件地址，不将内容带入回执。
            var checks = new LinkedHashMap<String, DirtyMarkTransfer>();
            try {
                for (var field : choice.pack.section(Side.SERVER).values().values()) {
                    String path = field.toJava(String.class);
                    if (checks.containsKey(path)) continue;
                    var mark = new DirtyMarkTransfer();
                    checks.put(path, mark);
                    if (IssuedHandle.failed(choice.pack.source().read(path, mark)))
                        return IssuedHandle.error("PACK_NOT_SELECTABLE");
                }
            } catch (IOException | IllegalArgumentException | SecurityException invalid) {
                return IssuedHandle.error("PACK_NOT_SELECTABLE");
            }
            if (storage.snapshot() == null || !choice.live()) return IssuedHandle.error("REAPPLY");
            ((AccountTable) active).prepareSelection(new Approval(choice, checks));
            return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of(ControlPack.SELECTION, key));
        }, Thread::startVirtualThread);
    }
}
