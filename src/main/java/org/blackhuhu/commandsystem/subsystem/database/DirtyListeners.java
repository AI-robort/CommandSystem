package org.blackhuhu.commandsystem.subsystem.database;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;

import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/** 每个可监听的数据目标持有一份。读取快照和 add 应在同一个读临界区内完成。 */
public final class DirtyListeners {
    private final Set<DirtyMarkTransfer> listeners = Collections.newSetFromMap(new WeakHashMap<>());

    public synchronized void add(DirtyMarkTransfer dirty) {
        if (dirty != null) listeners.add(dirty);
    }

    /** 数据提交后调用，只置脏，不执行调用方的业务逻辑。 */
    public synchronized void markDirty() {
        listeners.forEach(DirtyMarkTransfer::markDirty);
    }

    /** 弱引用清除与入队分两步完成。迭代器会跳过已经清除但尚未出队的项。 */
    public synchronized boolean isEmpty() {
        return !listeners.iterator().hasNext();
    }

    public synchronized int size() {
        int live = 0;
        for (DirtyMarkTransfer ignored : listeners) live++;
        return live;
    }
}
