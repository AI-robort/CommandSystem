package org.blackhuhu.commandsystem.database.table;

import org.blackhuhu.commandsystem.api.database.storage.StorageContext;
import org.blackhuhu.commandsystem.api.database.storage.StoragePersistence;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

import java.util.Optional;

/** 一次同步初始化的参数。节点随实例存活，读档动作只在本次调用中可用。 */
final class StorageContextImpl implements StorageContext, AutoCloseable {
    private final DataObject data;
    private final DataNode node;
    private Thread owner = Thread.currentThread();
    private StoragePersistence restore;

    StorageContextImpl(DataObject data, DataNode node, StoragePersistence restore) {
        this.data = data;
        this.node = node;
        this.restore = restore;
    }

    @Override public DataObject data() { return data; }
    @Override public DataNode node() { return node; }

    @Override public void load() {
        if (owner != Thread.currentThread()) throw new IllegalStateException("读档只允许在本次 init 内执行");
        var action = restore;
        restore = null;
        if (action != null) {
            try (var input = new Input(node)) {
                action.load(input);
            }
        }
    }

    @Override public void close() {
        owner = null;
        restore = null;
    }

    /** 旧读档接口只能在本次 load 回调中使用，不能保留对表的访问。 */
    private static final class Input implements StoragePersistence.Reader, AutoCloseable {
        private Thread owner = Thread.currentThread();
        private DataNode node;

        Input(DataNode node) { this.node = node; }

        private DataNode node() {
            if (Thread.currentThread() != owner) throw new IllegalStateException("读档入口已失效");
            return node;
        }

        @Override public boolean hasWorld() { return node().hasWorld(); }
        @Override public Optional<DataObject> world() {
            if (!hasWorld()) throw new IllegalStateException("客户端不能读取世界存档");
            return node.get();
        }
        @Override public Optional<DataObject> config(String file) { return node().getConfig(file); }

        @Override public void close() {
            owner = null;
            node = null;
        }
    }
}
