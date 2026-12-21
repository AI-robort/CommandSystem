package org.blackhuhu.commandsystem.database.table;

import org.blackhuhu.commandsystem.api.database.storage.StoragePersistence;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 表提供的两种读写能力。每个节点的世界数据按完整键路径隔离，配置文件由模块命名。 */
record StorageIO(Map<List<String>, StorageSnapshot> world, ConfigFiles files) {
    /** 读写入口只在模块的同步回调期间有效。 */
    private abstract static class Access implements AutoCloseable {
        private Thread owner = Thread.currentThread();
        private StorageIO io;
        final List<String> path;

        Access(StorageIO io, List<String> path) {
            this.io = io;
            this.path = path;
        }

        final StorageIO io() {
            if (owner != Thread.currentThread()) throw new IllegalStateException("存储读写只允许在本次回调内执行");
            return io;
        }

        public final boolean hasWorld() { return io().world != null; }

        @Override public void close() {
            owner = null;
            io = null;
        }
    }

    void load(List<String> path, StoragePersistence storage) {
        try (var reader = new Input(this, path)) {
            storage.load(reader);
        }
    }

    private static final class Input extends Access implements StoragePersistence.Reader {
        Input(StorageIO io, List<String> path) { super(io, path); }

        @Override public Optional<DataObject> world() {
            if (!hasWorld()) throw new IllegalStateException("客户端不能读取世界存档");
            return Optional.ofNullable(io().world.get(path)).map(StorageSnapshot::restore);
        }

        @Override public Optional<DataObject> config(String file) {
            return io().files.read(file);
        }
    }

    Batch beginSave() { return new Batch(); }

    /** 一棵树先从子到父收集全部写入。模块失败时不发布本次结果。 */
    final class Batch {
        private final Map<List<String>, StorageSnapshot> snapshots = new HashMap<>();
        private final Map<Path, DataObject> configs = new LinkedHashMap<>();

        void save(List<String> path, StoragePersistence storage) {
            try (var writer = new Output(StorageIO.this, path, this)) {
                storage.save(writer);
            }
        }

        void commit() {
            configs.forEach(files::write);
            if (!snapshots.isEmpty()) {
                synchronized (world) { world.putAll(snapshots); }
            }
        }
    }

    private static final class Output extends Access implements StoragePersistence.Writer {
        private Batch batch;

        Output(StorageIO io, List<String> path, Batch batch) {
            super(io, path);
            this.batch = batch;
        }

        @Override public void world(DataObject data) {
            if (!hasWorld()) throw new IllegalStateException("客户端不能写入世界存档");
            batch.snapshots.put(path, StorageSnapshot.capture(data));
        }

        @Override public void config(String file, DataObject data) {
            var target = io().files.resolve(file);
            var copy = org.blackhuhu.commandsystem.util.data_object.DataObject.copyOf(data);
            if (batch.configs.putIfAbsent(target, copy) != null)
                throw new IllegalStateException("同一存储树重复写入配置 " + target);
        }

        @Override public void close() {
            super.close();
            batch = null;
        }
    }
}
