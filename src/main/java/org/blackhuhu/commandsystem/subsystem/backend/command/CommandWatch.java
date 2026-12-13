package org.blackhuhu.commandsystem.subsystem.backend.command;

import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;

/** 宿主侧每条监听独占一个标记。刷新沿用原标记，关闭后不再复用。 */
public interface CommandWatch extends Command.Watch {
    /** 包括正在等待首次查询完成的监听。 */
    default boolean registered(DirtyMarkTransfer dirty) { return watching(dirty); }

    /** 区分被撤销的查询与正常交付的一次性结果或业务错误。 */
    default boolean invalidated(DirtyMarkTransfer dirty) { return false; }

    /** 首次成功回执后判断该入口是否接受了持续监听。 */
    boolean watching(DirtyMarkTransfer dirty);

    /** 注销监听。已在途的通知也不能再启动一次新调用。 */
    void unwatch(DirtyMarkTransfer dirty);

    /** 弱持有关闭回调，由监听方保持强引用。登记时已失效则立即调用。 */
    void onClose(DirtyMarkTransfer dirty, Runnable callback);
}
