package org.blackhuhu.commandsystem.database.table;

import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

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

    private final Map<List<String>, StorageSnapshot> saved = new HashMap<>();
    private final Map<List<String>, Change> pending = new HashMap<>();
    private final Map<List<String>, Object> generations = new HashMap<>();
    private volatile boolean world;
    private boolean closed;

    boolean hasWorld() { return world; }

    synchronized void restore(Map<List<String>, StorageSnapshot> initial) {
        saved.putAll(initial);
        world = true;
    }

    synchronized StorageSnapshot read(List<String> path) {
        var change = pending.get(path);
        return change == null ? saved.get(path) : change.value();
    }

    /** 沿用旧 save(Writer) 的整树提交。已通过节点独立发布的快照优先。 */
    synchronized void saveLegacy(Map<List<String>, StorageSnapshot> snapshots) {
        saved.putAll(snapshots);
    }

    synchronized Map<List<String>, StorageSnapshot> checkpoint() {
        pending.forEach((path, change) -> {
            if (change.value() == null) saved.remove(path);
            else saved.put(path, change.value());
        });
        pending.clear();
        return world ? Map.copyOf(saved) : Map.of();
    }

    /** 非超时的停止异常沿用整棵树回退规则，其他根的快照仍然可以交付。 */
    synchronized void discard(List<String> path) {
        pending.keySet().removeIf(key -> under(key, path));
    }

    synchronized void close() {
        closed = true;
        generations.clear();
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
                        generations.putAll(renewed);
                        pending.putAll(draft);
                        published = true;
                    }
                } finally {
                    draft.clear();
                    renewed.clear();
                }
            }
        }

        void revoke(boolean discard) {
            synchronized (SnapshotTree.this) {
                valid = false;
                if (discard) pending.values().removeIf(change -> change.source() == source);
            }
        }

        /** 手动释放超时仍保留实例和上次快照。只有下一次明确停止才允许提交最终状态。 */
        void pauseWrites(boolean pause) {
            synchronized (SnapshotTree.this) {
                writesPaused = pause;
                if (pause) pending.values().removeIf(change -> change.source() == source);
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
                    // 只在本次 init 成功后撤销原入口，失败时模块仍可使用原节点。
                    for (var path : generations.keySet())
                        if (under(path, child)) access.renewed.put(path, new Object());
                } else {
                    generations.keySet().removeIf(candidate -> under(candidate, child));
                }
            }
        }
    }
}
