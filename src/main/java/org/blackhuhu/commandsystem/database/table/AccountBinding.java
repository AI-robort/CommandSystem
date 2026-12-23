package org.blackhuhu.commandsystem.database.table;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;

/** 每次选表绑定独立失效。即使切回同一账号，先前的权限桥也不会重新有效。 */
final class AccountBinding {
    private final ChangeSignal invalidated = new ChangeSignal();
    volatile boolean live = true;

    void watch(DirtyMarkTransfer mark) {
        invalidated.watch(mark);
        if (!live) mark.markDirty();
    }

    Runnable revoke() {
        live = false;
        return invalidated.advance();
    }
}
