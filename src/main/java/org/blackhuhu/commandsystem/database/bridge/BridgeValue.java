package org.blackhuhu.commandsystem.database.bridge;

import org.blackhuhu.commandsystem.api.DataObject;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * 桥所属存储的一个数据项。独立读取已发布值，事务内的修改只在提交时安装。
 * install 只替换状态，可用原值恢复；对外通知和不可撤销的动作留给 published。
 */
public final class BridgeValue {
    // 每次发布有独立身份。即使再次安装同一份快照，也能识别两次读取之间发生过提交。
    record Published(DataObject data) {}

    private volatile Published current;
    private final Consumer<DataObject> install;
    private final Runnable published;

    public BridgeValue(DataObject initial, Consumer<DataObject> install, Runnable published) {
        this.current = new Published(snapshot(initial));
        this.install = Objects.requireNonNull(install);
        this.published = Objects.requireNonNull(published);
    }

    static DataObject snapshot(DataObject data) {
        if (!(data instanceof org.blackhuhu.commandsystem.util.data_object.DataObject))
            throw new IllegalArgumentException("桥调用需要受管的数据对象");
        return org.blackhuhu.commandsystem.util.data_object.DataObject.copyOf(data);
    }

    public DataObject get() {
        return snapshot(BridgeTransaction.activeBridge().read(this));
    }

    public void set(DataObject next) {
        BridgeTransaction.activeBridge().stage(this, snapshot(next));
    }

    public DataObject committed() { return snapshot(current.data()); }

    Published current() { return current; }

    void apply(Published next) {
        current = next;
        install.accept(snapshot(next.data()));
    }

    void notifyChange() { published.run(); }
}
