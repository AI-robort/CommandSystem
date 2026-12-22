package org.blackhuhu.commandsystem.database.table;

import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** 一张账号表的快照。路径按键分段，与世界存档使用同一格式，更新单个节点无需重建父对象。 */
final class SnapshotTree {
    // 删除用空值表示。记录提交来源，以便停止超时时只放弃该实例尚未保存的变更。
    private record Change(Object source, StorageSnapshot value) {}
    private record ConfigChange(List<String> path, Change change) {}

    private final ConfigFiles files;
    private final Map<Path, ConfigChange> configs = new HashMap<>();
    private final Map<Path, List<String>> owners = new HashMap<>();
    private Map<List<String>, StorageSnapshot> saved = Map.of();
    private final Map<List<String>, Change> pending = new HashMap<>();
    private final Map<List<String>, Object> generations = new HashMap<>();
    private final Set<List<String>> stopping = new HashSet<>();
    private Runnable changed = () -> {};
    private volatile boolean world;
    private boolean closed;

    SnapshotTree(ConfigFiles files) { this.files = files; }

    boolean hasWorld() { return world; }

    synchronized void restore(Map<List<String>, StorageSnapshot> initial, Runnable changed) {
        saved = Map.copyOf(initial);
        this.changed = changed;
        world = true;
    }

    private StorageSnapshot read(List<String> path) {
        var change = pending.get(path);
        return change == null ? saved.get(path) : change.value();
    }

    /** 停止期间提交的最后一帧，必须等 stop 成功后才能参加保存。 */
    synchronized void hold(List<String> path) {
        stopping.add(path);
    }

    synchronized void resume(List<String> path) {
        stopping.remove(path);
        if (!pending.isEmpty() || !configs.isEmpty()) changed.run();
    }

    private boolean settling(List<String> path) {
        for (var prefix : stopping) if (under(path, prefix)) return true;
        return false;
    }

    synchronized Map<List<String>, StorageSnapshot> saved() { return saved; }

    /** 只合并实际变更，未触碰的节点复用旧快照。 */
    private void commitNodes() {
        Map<List<String>, StorageSnapshot> next = null;
        var updates = pending.entrySet().iterator();
        while (updates.hasNext()) {
            var entry = updates.next();
            var path = entry.getKey();
            if (settling(path)) continue;
            var value = entry.getValue().value();
            updates.remove();
            if (Objects.equals(saved.get(path), value)) continue;
            if (next == null) next = new HashMap<>(saved);
            if (value == null) next.remove(path);
            else next.put(path, value);
        }
        if (next != null) saved = Map.copyOf(next);
    }

    /** 普通保存取全表变更。手动释放只刷出已停稳分支的配置，世界数据仍随下一次世界保存提交。 */
    void checkpoint(List<String> releasing) {
        synchronized (files) {
            Map<Path, ConfigChange> batch;
            synchronized (this) {
                if (releasing.isEmpty()) commitNodes();
                if (configs.isEmpty()) return;
                batch = new HashMap<>();
                configs.forEach((file, value) -> {
                    if (releasing.isEmpty() ? !settling(value.path()) : under(value.path(), releasing))
                        batch.put(file, value);
                });
            }
            // 写盘期间允许新提交，只清掉实际写出的那一版。
            IllegalStateException failure = null;
            for (var entry : batch.entrySet()) {
                try {
                    files.write(entry.getKey(), entry.getValue().change().value().restore());
                    synchronized (this) {
                        if (configs.get(entry.getKey()) == entry.getValue()) configs.remove(entry.getKey());
                    }
                } catch (RuntimeException problem) {
                    if (failure == null) failure = new IllegalStateException("账号配置文件写入失败");
                    failure.addSuppressed(problem);
                }
            }
            if (failure != null) throw failure;
        }
    }

    private void checkOwner(Path file, List<String> path) {
        var owner = owners.get(file);
        if (owner != null && !owner.equals(path)) throw new IllegalArgumentException("配置文件已由其他节点使用 " + file);
    }

    private void publish(Path file, ConfigChange change) {
        owners.put(file, change.path());
        configs.put(file, change);
    }

    private void discardSource(Object source) {
        pending.values().removeIf(change -> change.source() == source);
        configs.values().removeIf(value -> value.change().source() == source);
    }

    /** 非超时的停止异常沿用整棵树回退规则，其他根的快照仍然可以交付。 */
    synchronized void discard(List<String> path) {
        pending.keySet().removeIf(key -> under(key, path));
        configs.values().removeIf(value -> under(value.path(), path));
    }

    synchronized void close() {
        closed = true;
        generations.clear();
        stopping.clear();
        changed = () -> {};
    }

    private static boolean under(List<String> path, List<String> root) {
        return path.size() >= root.size() && path.subList(0, root.size()).equals(root);
    }

    private static List<String> append(List<String> path, String key) {
        if (key.isBlank() || key.equals(".") || key.equals("..") || key.contains("/") || key.contains("\\")
                || key.indexOf('\0') >= 0) throw new IllegalArgumentException("需要单个子键 " + key);
        var next = new ArrayList<>(path);
        next.add(key);
        return List.copyOf(next);
    }

    synchronized Access bind(List<String> path) {
        if (closed) throw new IllegalStateException("数据表已关闭");
        return new Access(path);
    }

    /** 每次创建存储绑定一次。init 中的写入在成功返回后才发布，不在账号锁内执行业务。 */
    final class Access {
        private final Object source = new Object();
        private final View node;
        private boolean valid = true;
        private boolean published;
        private boolean writesPaused;
        private Thread initializing;
        private final Map<List<String>, Change> draft = new HashMap<>();
        private final Map<Path, ConfigChange> draftFiles = new HashMap<>();
        private final Map<List<String>, Object> renewed = new HashMap<>();

        private Access(List<String> path) { node = new View(this, path); }

        DataNode node() { return node; }

        void beginInit() {
            synchronized (SnapshotTree.this) {
                node.check();
                initializing = Thread.currentThread();
            }
        }

        void endInit(boolean success) {
            synchronized (SnapshotTree.this) {
                initializing = null;
                try {
                    if (success) {
                        node.check();
                        checkWritable();
                        draftFiles.forEach((file, value) -> checkOwner(file, value.path()));
                        generations.putAll(renewed);
                        if (!renewed.isEmpty()) configs.values().removeIf(value -> renewed.containsKey(value.path()));
                        pending.putAll(draft);
                        draftFiles.forEach(SnapshotTree.this::publish);
                        if (!draft.isEmpty() || !draftFiles.isEmpty()) changed.run();
                        published = true;
                    }
                } finally {
                    draft.clear();
                    draftFiles.clear();
                    renewed.clear();
                }
            }
        }

        void revoke(boolean discard) {
            synchronized (SnapshotTree.this) {
                valid = false;
                if (discard) discardSource(source);
            }
        }

        /** 手动释放超时仍保留实例和上次快照。只有下一次明确停止才允许提交最终状态。 */
        void pauseWrites(boolean pause) {
            synchronized (SnapshotTree.this) {
                writesPaused = pause;
                if (pause) discardSource(source);
            }
        }

        private boolean staging() { return initializing == Thread.currentThread(); }

        private Object generation(List<String> path) {
            if (staging() && renewed.containsKey(path)) return renewed.get(path);
            return generations.get(path);
        }

        private void checkWritable() {
            if (writesPaused) throw new IllegalStateException("存储停止超时，不能提交迟到的快照");
        }

        private void write(List<String> path, StorageSnapshot snapshot) {
            checkWritable();
            (staging() ? draft : pending).put(path, new Change(source, snapshot));
            if (!staging()) changed.run();
        }

        private ConfigChange config(Path file, List<String> path) {
            checkOwner(file, path);
            var value = staging() ? draftFiles.get(file) : null;
            if (value != null && !value.path().equals(path))
                throw new IllegalArgumentException("配置文件已由其他节点使用 " + file);
            return value != null ? value : configs.get(file);
        }

        private StorageSnapshot value(List<String> path) {
            var change = staging() ? draft.get(path) : null;
            return change == null ? read(path) : change.value();
        }

        private Set<List<String>> paths() {
            var paths = new HashSet<>(saved.keySet());
            paths.addAll(pending.keySet());
            if (staging()) paths.addAll(draft.keySet());
            return paths;
        }
    }

    /** 对模块只公开本节点和向下的操作。移除子树后，旧节点不能写入同名的新实例。 */
    private final class View implements DataNode {
        private final Access access;
        private final List<String> path;
        private final Object generation;

        View(Access access, List<String> path) {
            this.access = access;
            this.path = path;
            generations.computeIfAbsent(path, ignored -> new Object());
            generation = access.generation(path);
        }

        private void check() {
            if (closed || !access.valid || access.generation(path) != generation)
                throw new IllegalStateException("数据节点已失效 " + path);
            if (!access.published && access.initializing != null && !access.staging())
                throw new IllegalStateException("存储尚未初始化完成 " + path);
        }

        @Override public String key() {
            synchronized (SnapshotTree.this) {
                check();
                return path.getLast();
            }
        }

        @Override public boolean hasWorld() {
            synchronized (SnapshotTree.this) {
                check();
                return world;
            }
        }

        @Override public Optional<DataObject> getConfig(String name) {
            var file = files.resolve(name);
            ConfigChange submitted;
            synchronized (SnapshotTree.this) {
                check();
                submitted = access.config(file, path);
            }
            return submitted == null ? files.read(name) : Optional.of(submitted.change().value().restore());
        }

        @Override public void putConfig(String name, DataObject data) {
            var file = files.resolve(name);
            var snapshot = StorageSnapshot.capture(Objects.requireNonNull(data));
            synchronized (SnapshotTree.this) {
                check();
                access.checkWritable();
                access.config(file, path);
                var value = new ConfigChange(path, new Change(access.source, snapshot));
                if (access.staging()) access.draftFiles.put(file, value);
                else {
                    publish(file, value);
                    changed.run();
                }
            }
        }

        @Override public Optional<DataObject> get() {
            StorageSnapshot value;
            synchronized (SnapshotTree.this) {
                check();
                value = access.value(path);
            }
            return Optional.ofNullable(value).map(StorageSnapshot::restore);
        }

        @Override public void put(DataObject data) {
            var snapshot = StorageSnapshot.capture(Objects.requireNonNull(data));
            synchronized (SnapshotTree.this) {
                check();
                access.write(path, snapshot);
            }
        }

        @Override public DataNode child(String key) {
            var child = append(path, key);
            synchronized (SnapshotTree.this) {
                check();
                return new View(access, child);
            }
        }

        @Override public Set<String> childKeys() {
            synchronized (SnapshotTree.this) {
                check();
                var keys = new HashSet<String>();
                for (var candidate : access.paths()) {
                    if (candidate.size() > path.size() && under(candidate, path) && access.value(candidate) != null)
                        keys.add(candidate.get(path.size()));
                }
                return Set.copyOf(keys);
            }
        }

        @Override public void remove(String key) {
            var child = append(path, key);
            synchronized (SnapshotTree.this) {
                check();
                access.checkWritable();
                for (var candidate : access.paths())
                    if (under(candidate, child)) access.write(candidate, null);
                if (access.staging()) {
                    access.draftFiles.values().removeIf(value -> under(value.path(), child));
                    // 只在本次 init 成功后撤销原入口，失败时模块仍可使用原节点。
                    for (var path : generations.keySet())
                        if (under(path, child)) access.renewed.put(path, new Object());
                } else {
                    configs.values().removeIf(value -> under(value.path(), child));
                    generations.keySet().removeIf(candidate -> under(candidate, child));
                }
            }
        }
    }
}
