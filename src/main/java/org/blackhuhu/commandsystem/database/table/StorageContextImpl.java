package org.blackhuhu.commandsystem.database.table;

import org.blackhuhu.commandsystem.api.database.storage.StorageContext;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

/** 一次同步初始化的参数。节点随实例存活，读档动作只在本次调用中可用。 */
final class StorageContextImpl implements StorageContext, AutoCloseable {
    private final DataObject data;
    private final DataNode node;
    private Thread owner = Thread.currentThread();
    private Runnable restore;

    StorageContextImpl(DataObject data, DataNode node, Runnable restore) {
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
        if (action != null) action.run();
    }

    @Override public void close() {
        owner = null;
        restore = null;
    }
}
