package org.blackhuhu.commandsystem.database.file;

import org.blackhuhu.commandsystem.api.database.file.FileWebParser;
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

import java.util.Map;
import java.util.concurrent.CompletionStage;

/** 一次签发只绑定项目根清单的本端键。每次读取重新解析引用，保留本次申请者的权限。 */
@Version("1.0")
@RegisterDataHandle(value = "get_build", localOnly = true)
public final class GetBuildHandle {
    private final AccountTable issuer;
    private final String key;
    private volatile GuardedBridge<?> dependency;

    private GetBuildHandle(AccountTable issuer, String key) {
        this.issuer = issuer;
        this.key = key;
    }

    public static DataHandle getHandle(DataTable table, DataObject input) {
        if (!(table instanceof AccountTable issuer) || input == null || input.values().size() != 1)
            return table.handle(Map.of());
        var value = input.get("key").filter(v -> !v.current().isNull()).map(v -> v.toJava(Object.class)).orElse(null);
        if (!(value instanceof String key) || key.isBlank() || !key.equals(key.strip()) || key.indexOf('\0') >= 0)
            return table.handle(Map.of());
        var lookup = new GetBuildHandle(issuer, key);
        var storage = table.bridges(DefaultBuild.KEY, DefaultBuild.class);
        return table.handle(Map.of("read", storage.watch((build, active, mark) ->
                build.readKey(lookup, mark), () -> true)));
    }

    CompletionStage<DataObject> read(BuildReaderImpl builds, DirtyMarkTransfer dirty) {
        // 分区在资源加载时按逻辑端选定。只查直接键，禁止调用方传入端别、清单或文件地址。
        var snapshot = builds.sources();
        if (snapshot == null) return IssuedHandle.failure("BUILD_UNAVAILABLE");
        var section = snapshot.section();
        if (IssuedHandle.failed(section)) return IssuedHandle.failure("BUILD_UNAVAILABLE");
        var field = section.get(key);
        if (field.isEmpty()) return IssuedHandle.failure("KEY_NOT_FOUND");
        if (field.get().current().isNull() || !(field.get().toJava(Object.class) instanceof String address))
            return IssuedHandle.failure("INVALID_REFERENCE");

        var ref = builds.resolve(address);
        if (ref == null || ref.handle().equals("get_build")) return IssuedHandle.failure("INVALID_REFERENCE");
        boolean file = ref.handle().equals(CommandSystemFiles.KEY) || ref.handle().equals(DefaultBuild.RESOURCE_HANDLE);
        boolean web;
        try {
            web = file && FileWebStorage.supports(issuer, builds, address);
        } catch (IllegalArgumentException invalid) {
            return IssuedHandle.failure("INVALID_PATH");
        }
        DataHandle target = web
                ? issuer.issueLocal(FileWebParser.ROOT, new org.blackhuhu.commandsystem.util.data_object.DataObject(
                        Map.of(FileWebHandle.ROOT, address)))
                : issuer.issueLocal(ref.handle(), ref.request());
        return target.get("read", null).thenApply(answer -> {
            if (builds.sources() != snapshot || !issuer.valid()) return IssuedHandle.error("REAPPLY");
            if (IssuedHandle.failed(answer)) return answer;
            if (!(target.getBridges().get("read") instanceof GuardedBridge<?> granted) || !granted.authorized())
                return IssuedHandle.error("REAPPLY");
            subscribe(granted, dirty);
            if (!web) return answer;
            var graph = answer.get(FileWebHandle.ROOT).orElseThrow().toJava(FileWebHandle.class);
            return new org.blackhuhu.commandsystem.util.data_object.DataObject().withLocal(FileWebHandle.ROOT, graph.root());
        });
    }

    /** 本次签发保活当前依赖。重载切换目标后，旧路径的通知不再影响此桥。 */
    private synchronized void subscribe(GuardedBridge<?> next, DirtyMarkTransfer dirty) {
        if (dependency != null) dependency.onDirty(null);
        dependency = next;
        next.onDirty(() -> {
            if (dependency == next) dirty.markDirty();
        });
    }
}
