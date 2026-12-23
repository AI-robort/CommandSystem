package org.blackhuhu.commandsystem.database.table;

import net.minecraft.util.thread.BlockableEventLoop;
import org.jetbrains.annotations.ApiStatus;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 整批表共用停止期限。过期分支退回上一次世界快照，完成通知不能复活已关闭的节点。 */
@ApiStatus.Internal
public final class TableShutdown {
    private static final System.Logger LOG = System.getLogger(TableShutdown.class.getName());

    private TableShutdown() {}

    public static Map<UUID, Map<List<String>, NodeSnapshot>> finish(Collection<AccountTable> tables,
            BlockableEventLoop<?> main, Map<UUID, Map<List<String>, NodeSnapshot>> saved) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        var pending = new LinkedHashMap<AccountTable, Map<List<String>, CompletableFuture<Void>>>();
        for (var table : tables) {
            var state = table.state;
            var tasks = new LinkedHashMap<List<String>, CompletableFuture<Void>>();
            synchronized (state) {
                state.stopping = true;
                for (var slot : state.slots.values()) {
                    if (slot.ready == null) continue;
                    var ready = slot.ready;
                    var idle = slot.idle;
                    tasks.put(slot.path, ready.thenComposeAsync(storage -> {
                        var edit = new TableEdit(state, () -> state.lifetime.live, true);
                        var node = new AccountNode(state, slot, edit, () -> state.lifetime.live);
                        return storage.stop(node).thenCombine(idle, (stopped, finished) -> {
                            edit.commit();
                            return (Void) null;
                        });
                    }, Thread::startVirtualThread));
                }
            }
            pending.put(table, tasks);
        }
        var all = CompletableFuture.allOf(pending.values().stream().flatMap(t -> t.values().stream())
                .toArray(CompletableFuture[]::new));
        if (main != null && main.isSameThread()) {
            main.managedBlock(() -> all.isDone() || System.nanoTime() >= deadline);
        } else {
            try {
                all.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (TimeoutException | ExecutionException ignored) {
                // 下方按实际未完成的路径分别回退。
            }
        }
        // 在同一时间点冻结本批超时结果，不能因为逐表收尾让后面的账号多获得一轮写入机会。
        pending.values().forEach(tasks -> tasks.values().forEach(future -> future.cancel(false)));
        var result = new LinkedHashMap<UUID, Map<List<String>, NodeSnapshot>>();
        pending.forEach((table, tasks) -> {
            var id = table.state.account;
            var records = new LinkedHashMap<>(table.freeze());
            tasks.forEach((root, future) -> {
                if (future.isDone() && !future.isCompletedExceptionally()) return;
                LOG.log(System.Logger.Level.WARNING, "账号停止失败或超时，保留原快照 " + id + " " + root);
                records.keySet().removeIf(path -> TableState.under(path, root));
                if (id != null) saved.getOrDefault(id, Map.of()).forEach((path, data) -> {
                    if (TableState.under(path, root)) records.put(path, data);
                });
            });
            if (id != null) result.put(id, Map.copyOf(records));
        });
        return Map.copyOf(result);
    }
}
