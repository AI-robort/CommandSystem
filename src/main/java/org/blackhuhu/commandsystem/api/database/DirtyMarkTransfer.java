package org.blackhuhu.commandsystem.api.database;

import org.blackhuhu.commandsystem.api.DataObject;
import org.jetbrains.annotations.ApiStatus;

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * 由调用方持有的脏标记。每个新对象初始为净，三个操作均为线程安全的原子操作。
 * 调用方可在多次 {@link DatabaseRegistry#read(String, DataObject, DirtyMarkTransfer)}
 * 中传入同一个标记。任一目标更新都会置脏，多次更新合并为一次待刷新状态。
 * 标记不记录哪个目标发生了变化。需要分别刷新时，各自使用独立标记。
 *
 * <p>调用方在自己的生命周期内强持有标记，数据源、注册表和请求桩只弱引用它。
 * 清除脏状态不取消监听。弱引用被清除后跳过并清理该项，账号绑定失效或断连时
 * 立即停用相关监听。不同调用方需要独立置净时，不应共用一个标记。
 */
public final class DirtyMarkTransfer {
    private final AtomicBoolean dirty = new AtomicBoolean();
    private final Link link;

    public DirtyMarkTransfer() {
        this.link = null;
    }

    private DirtyMarkTransfer(Link link) {
        this.link = link;
    }

    /**
     * 置脏。已脏时保持脏状态。数据源在变更提交并释放写锁后调用，不触发读取。
     */
    public void markDirty() {
        dirty.set(true);
        if (link != null) link.forward();
    }

    /**
     * 由持有方原子地取出原状态并置净。返回 true 时开始刷新整组数据。
     * 置净之后到达的新变更留给下一轮，刷新成功后无需再置净，失败时应重新置脏。
     *
     * @return 置净前为脏时返回 true，原本为净时返回 false
     */
    public boolean markClean() {
        return dirty.getAndSet(false);
    }

    /**
     * 查询当前状态，不置净，不触发读取。
     *
     * @return 自创建或最近一次置净以来，至少收到过一次置脏时返回 true
     */
    public boolean isDirty() {
        return dirty.get();
    }

    /** 注册表内部的弱连接。读取成功前暂存变化，失效的绑定不能再通知调用方。 */
    @ApiStatus.Internal
    public static final class Link {
        private final WeakReference<DirtyMarkTransfer> target;
        private final BooleanSupplier valid;
        private final DirtyMarkTransfer source = new DirtyMarkTransfer(this);
        private volatile boolean active;

        public Link(DirtyMarkTransfer target, BooleanSupplier valid) {
            this.target = new WeakReference<>(target);
            this.valid = valid;
        }

        public DirtyMarkTransfer source() {
            return source;
        }

        public boolean live() {
            return target.get() != null && valid.getAsBoolean();
        }

        public void activate() {
            active = true;
            forward();
        }

        private void forward() {
            if (!active || !source.markClean()) return;
            DirtyMarkTransfer mark = target.get();
            if (mark != null && valid.getAsBoolean()) mark.markDirty();
        }
    }
}
