package org.blackhuhu.commandsystem.database.bridge;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.stamp.Stamp;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;

import java.util.List;
import java.util.WeakHashMap;

/** 变化次数由数据源记录，是否需要刷新由每个读取者独立记录。 */
public final class ChangeSignal {
    private final ProducerStamp stamp = new ProducerStamp();
    private final WeakHashMap<DirtyMarkTransfer, Boolean> listeners = new WeakHashMap<>();

    /** 登记新依赖时返回它尚未观察到的变化，已登记的依赖由 changed 正常通知。 */
    public synchronized boolean watch(DirtyMarkTransfer mark) {
        return listeners.put(mark, true) == null && stamp.value() != 0;
    }

    public Stamp snapshot() {
        return stamp.snapshot();
    }

    public boolean current(Stamp version) {
        return stamp.same(version);
    }

    public void changed() {
        List<DirtyMarkTransfer> marks;
        synchronized (this) {
            stamp.now();
            marks = List.copyOf(listeners.keySet());
        }
        marks.forEach(DirtyMarkTransfer::markDirty);
    }
}
