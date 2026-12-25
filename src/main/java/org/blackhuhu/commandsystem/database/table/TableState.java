package org.blackhuhu.commandsystem.database.table;

import org.blackhuhu.commandsystem.database.registry.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatchService;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;
import org.blackhuhu.commandsystem.util.Side;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/** 账号持有路径和运行态。存储对象始终向本端注册表借用，任何业务回调都在表锁外执行。 */
final class TableState {
    record Value(NodeSnapshot snapshot, Map<String, ValueContainer> locals) {}

    static final class Slot {
        final List<String> path;
        Value value;
        DataObject initial;
        DataStorage storage;
        CompletableFuture<DataStorage> ready;
        CompletableFuture<Void> idle = CompletableFuture.completedFuture(null);
        int calls;

        Slot(List<String> path, NodeSnapshot snapshot) {
            this.path = path;
            this.value = new Value(snapshot, Map.of());
        }
    }

    final DatabaseRegistryImpl registry;
    final UUID account;
    final boolean system;
    final boolean publicOnly;
    final Runnable changed;
    final Supplier<FileWatchService> watcher;
    final AccountBinding lifetime = new AccountBinding();
    final Map<List<String>, Slot> slots = new LinkedHashMap<>();
    private final Map<List<String>, ChangeSignal> signals = new LinkedHashMap<>();
    volatile boolean stopping;

    TableState(DatabaseRegistryImpl registry, UUID account, boolean system, Map<List<String>, NodeSnapshot> initial,
               Runnable changed, Supplier<FileWatchService> watcher) {
        this.registry = registry;
        this.account = account;
        this.system = system;
        this.publicOnly = account == null && registry.side() == Side.SERVER;
        this.changed = changed;
        this.watcher = watcher;
        initial.forEach((path, value) -> slots.put(path, new Slot(path, value)));
    }

    static List<String> child(List<String> parent, String key) {
        if (key.isBlank() || key.startsWith("/") || key.indexOf('\\') >= 0 || key.indexOf('\0') >= 0
                || key.length() >= 3 && key.charAt(1) == ':' && key.charAt(2) == '/')
            throw new IllegalArgumentException("无效的账号节点键");
        for (String segment : key.split("/", -1))
            if (segment.equals(".") || segment.equals("..")) throw new IllegalArgumentException("节点键不能越界");
        var path = new ArrayList<>(parent);
        path.add(key);
        return List.copyOf(path);
    }

    static boolean under(List<String> path, List<String> root) {
        return path.size() >= root.size() && path.subList(0, root.size()).equals(root);
    }

    synchronized Slot slot(List<String> path) {
        if (!lifetime.live) throw new IllegalStateException("账号表已关闭");
        return slots.computeIfAbsent(path, key -> new Slot(key, NodeSnapshot.EMPTY));
    }

    synchronized ChangeSignal signal(List<String> path) {
        return signals.computeIfAbsent(path, key -> new ChangeSignal());
    }

    // 在表锁内更新依赖的刻度，释放锁后才执行返回的通知。
    Runnable advance(Iterable<List<String>> paths) {
        var notify = new ArrayList<Runnable>();
        signals.forEach((watched, signal) -> {
            for (var path : paths) {
                if (ChangeSignal.related(watched, path)) {
                    notify.add(signal.advance());
                    break;
                }
            }
        });
        return () -> notify.forEach(Runnable::run);
    }

    synchronized Map<List<String>, NodeSnapshot> snapshots() {
        var result = new LinkedHashMap<List<String>, NodeSnapshot>();
        slots.forEach((path, slot) -> {
            if (!slot.value.snapshot.empty()) result.put(path, slot.value.snapshot);
        });
        return Map.copyOf(result);
    }

    // 首次加载合并至本表该路径的同一阶段。绑定失败只撤回本次尝试，保留原快照。
    synchronized CompletableFuture<DataStorage> load(List<String> path) {
        if (stopping || !lifetime.live) return CompletableFuture.failedFuture(new IllegalStateException("账号表已停用"));
        var slot = slot(path);
        if (slot.ready != null) return slot.ready;
        var result = new CompletableFuture<DataStorage>();
        slot.ready = result;
        Thread.startVirtualThread(() -> {
            try {
                DataStorage storage = resolve(path);
                if (!publicOnly) TableEdit.initialize(this, slot, () -> lifetime.live,
                        node -> storage.load(node, slot.initial == null ? null : slot.initial.copy()));
                synchronized (this) {
                    require(slot);
                    slot.storage = storage;
                    slot.initial = null;
                }
                result.complete(storage);
            } catch (Throwable error) {
                synchronized (this) {
                    if (slot.ready == result) slot.ready = null;
                }
                result.completeExceptionally(error);
            }
        });
        return result;
    }

    private DataStorage resolve(List<String> path) {
        if (path.size() == 1) return registry.get(path.getFirst()).toCompletableFuture().join();
        var declaration = registry.storages().get(path);
        if (declaration != null) return declaration.get();
        var parent = load(path.subList(0, path.size() - 1)).join();
        var child = parent.child(path.getLast());
        if (child == null) throw new NoSuchElementException("未登记存储 " + path);
        return child;
    }

    void require(Slot slot) {
        if (!lifetime.live || slots.get(slot.path) != slot) throw new IllegalStateException("账号节点已失效 " + slot.path);
    }

    CompletionStage<Slot> acquire(List<String> path) {
        var ready = load(path);
        return ready.thenCompose(storage -> {
            synchronized (this) {
                if (!lifetime.live || stopping) throw new IllegalStateException("账号表已停用");
                var slot = slots.get(path);
                if (slot == null || slot.storage != storage) throw new IllegalStateException("账号节点已释放");
                if (slot.ready != ready) return acquire(path);
                if (slot.calls++ == 0) slot.idle = new CompletableFuture<>();
                return CompletableFuture.completedFuture(slot);
            }
        });
    }

    void finish(Slot slot) {
        CompletableFuture<Void> idle;
        synchronized (this) { idle = --slot.calls == 0 ? slot.idle : null; }
        if (idle != null) idle.complete(null);
    }

    synchronized CompletionStage<Void> update(List<String> path, DataObject input, AccountBinding binding) {
        if (stopping || !binding.live) return CompletableFuture.failedStage(new IllegalStateException("账号绑定已失效"));
        var slot = slot(path);
        var data = input == null ? null : input.copy();
        if (slot.ready == null) {
            slot.initial = data;
            return CompletableFuture.completedStage(null);
        }
        // 新调用等待本次更新，旧调用使用之前取得的节点完成。业务更新失败仍可使用原绑定。
        var before = slot.ready;
        var idle = slot.idle;
        var next = new CompletableFuture<DataStorage>();
        slot.ready = next;
        var done = new CompletableFuture<Void>();
        Thread.startVirtualThread(() -> {
            DataStorage storage = null;
            try {
                storage = before.join();
                idle.join();
                DataStorage owner = storage;
                TableEdit.initialize(this, slot, () -> binding.live, true, node -> owner.update(node, data));
                next.complete(storage);
                done.complete(null);
            } catch (Throwable error) {
                if (storage == null) {
                    synchronized (this) { if (slot.ready == next) slot.ready = null; }
                    next.completeExceptionally(error);
                } else next.complete(storage);
                done.completeExceptionally(error);
            }
        });
        return done.minimalCompletionStage();
    }

    boolean release(List<String> root) {
        Runnable notify;
        synchronized (this) {
            if (stopping || !lifetime.live) return false;
            var branch = slots.values().stream().filter(s -> under(s.path, root)).toList();
            if (branch.isEmpty() || branch.stream().anyMatch(s -> s.calls != 0 || s.ready != null && !s.ready.isDone()))
                return false;
            if (branch.stream().noneMatch(s -> s.storage != null || !s.value.locals.isEmpty())) return false;
            for (var old : branch) {
                var replacement = new Slot(old.path, old.value.snapshot);
                replacement.initial = old.initial;
                slots.put(old.path, replacement);
            }
            notify = advance(List.of(root));
        }
        notify.run();
        return true;
    }
}
