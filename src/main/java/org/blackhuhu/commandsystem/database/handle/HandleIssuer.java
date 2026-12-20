package org.blackhuhu.commandsystem.database.handle;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.handle.DataHandleProvider;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.PermissionBridge;
import org.blackhuhu.commandsystem.database.account.Binding;
import org.blackhuhu.commandsystem.database.bridge.GuardedBridge;
import org.blackhuhu.commandsystem.database.cache.BakeQueue;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;

/** 只在申请时调用静态方法。将本次授权和返回键绑定到每个获准的操作。 */
public final class HandleIssuer {
    private static final System.Logger LOG = System.getLogger(HandleIssuer.class.getName());
    private final BakeQueue queue;

    public HandleIssuer(BakeQueue queue) {
        this.queue = queue;
    }

    public DataHandle issue(Binding binding, String key, DataObject data, DataHandleProvider provider, Bake bake) {
        try {
            var handle = provider.getHandle(binding.table(), key, data);
            if (handle == null || handle.key().filter("200"::equals).isEmpty()) return IssuedHandle.rejected("DENIED");
            var approved = new LinkedHashMap<String, PermissionBridge>();
            handle.getBridges().forEach((name, bridge) -> {
                if (name.isBlank()) return;
                if (bridge instanceof GuardedBridge local) {
                    BakeQueue.Key cache = null;
                    if (bake != null && (bake.value().length == 0 || Arrays.asList(bake.value()).contains(name))) {
                        cache = new BakeQueue.Key(bake.shared() ? "shared" : binding.table().scope(), key, name);
                    }
                    var signed = local.issue(binding, queue, cache, bake != null && bake.reuseForArguments());
                    if (signed != null) approved.put(name, signed);
                } else {
                    approved.put(name, new BoundBridge(binding, bridge));
                }
            });
            return binding.valid() ? new IssuedHandle(approved) : IssuedHandle.rejected("REAPPLY");
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.WARNING, "句柄签发失败 " + key, failure);
            return IssuedHandle.rejected("ISSUE_FAILED");
        }
    }

    /** 自定义权限桥仍受签发绑定约束，不推断其写入语义或缓存资格。 */
    private record BoundBridge(Binding binding, PermissionBridge bridge) implements PermissionBridge {
        @Override public CompletionStage<Void> prepare() {
            if (!binding.valid()) return CompletableFuture.failedFuture(new IllegalStateException("绑定已失效"));
            return bridge.prepare().thenRun(() -> {
                if (!binding.valid()) throw new IllegalStateException("绑定已失效");
            });
        }

        @Override public CompletionStage<DataObject> call(DataObject data) {
            if (!binding.valid()) return CompletableFuture.completedFuture(IssuedHandle.error("REAPPLY"));
            return bridge.call(data).thenApply(value -> binding.valid() ? value : IssuedHandle.error("REAPPLY"));
        }

        @Override public BooleanSupplier getDirtyMark() {
            return () -> !binding.valid() || bridge.getDirtyMark().getAsBoolean();
        }
    }
}
