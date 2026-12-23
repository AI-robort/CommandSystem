package org.blackhuhu.commandsystem.database.bridge;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;

import java.util.List;
import java.util.WeakHashMap;

/** 数据源只弱引用包装的标记。通知前先固定收件人，回调不占用数据源的锁。 */
public final class ChangeSignal {
    private final WeakHashMap<DirtyMarkTransfer, Boolean> marks = new WeakHashMap<>();
    private final ProducerStamp version = new ProducerStamp();

    /** 父层和子层互相影响；同一层的不同兄弟分支互不影响。按段比较，键可包含斜杠。 */
    public static boolean related(List<String> left, List<String> right) {
        int shared = Math.min(left.size(), right.size());
        return left.subList(0, shared).equals(right.subList(0, shared));
    }

    public synchronized long watch(DirtyMarkTransfer mark) {
        marks.put(mark, Boolean.TRUE);
        return version.value();
    }

    public long version() { return version.value(); }

    public synchronized Runnable advance() {
        version.now();
        var targets = List.copyOf(marks.keySet());
        return () -> targets.forEach(DirtyMarkTransfer::markDirty);
    }

    public void changed() { advance().run(); }
}
