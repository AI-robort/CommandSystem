package org.blackhuhu.commandsystem.database.account;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.table.AccountTable;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** 每次绑定都产生新的授权，即使切回同一张表也不会恢复旧桥。 */
public final class Binding {
    private final AccountTable table;
    private final Object lifecycle;
    private final ChangeSignal revoked = new ChangeSignal();
    private volatile boolean active = true;

    public Binding(AccountTable table, Object lifecycle) {
        this.table = table;
        this.lifecycle = lifecycle;
    }

    public AccountTable table() {
        return table;
    }

    public boolean valid() {
        return active && table.active();
    }

    public void watch(DirtyMarkTransfer mark) {
        revoked.watch(mark);
        if (!valid()) mark.markDirty();
    }

    /** 只将最后一步提交与切号互斥。异步准备和回调都在锁外。 */
    public DataObject commit(BooleanSupplier allowed, Supplier<DataObject> action) {
        synchronized (lifecycle) {
            return valid() && allowed.getAsBoolean() ? action.get() : IssuedHandle.error("REAPPLY");
        }
    }

    public void revoke() {
        synchronized (lifecycle) {
            if (!active) return;
            active = false;
        }
        revoked.changed();
    }
}
