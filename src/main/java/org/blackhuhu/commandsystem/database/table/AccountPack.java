package org.blackhuhu.commandsystem.database.table;

import org.blackhuhu.commandsystem.register_list.FileModuleRegister;
import org.blackhuhu.commandsystem.subsystem.control_pack.ControlPack;
import org.blackhuhu.commandsystem.util.data_object.DataObject;
import org.blackhuhu.commandsystem.util.data_object.codec.SnapshotCodec;
import org.jetbrains.annotations.ApiStatus;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 沿用已有世界的选包节点。服务端只在建表时赋值，客户端只接受当前连接的绑定通知。 */
@ApiStatus.Internal
public final class AccountPack {
    static final List<String> PATH = FileModuleRegister.path(ControlPack.KEY);

    private AccountPack() {}

    private static NodeSnapshot image(String key) {
        if (key == null) return NodeSnapshot.EMPTY;
        var data = new DataObject(Map.of(ControlPack.SELECTION, key));
        return new NodeSnapshot(Objects.requireNonNull(SnapshotCodec.encode(data)), Map.of());
    }

    public static Map<List<String>, NodeSnapshot> initial(String key) {
        return key == null ? Map.of() : Map.of(PATH, image(key));
    }

    public static String key(AccountTable table) {
        var state = table.state;
        byte[] bytes;
        synchronized (state) {
            var slot = state.slots.get(PATH);
            if (slot == null) return null;
            bytes = slot.value.snapshot().data();
        }
        if (bytes == null) return null;
        var value = SnapshotCodec.decode(bytes).get(ControlPack.SELECTION)
                .filter(v -> !v.current().isNull()).map(v -> v.toJava(Object.class)).orElse(null);
        return value instanceof String key && !key.isBlank() ? key : null;
    }

    /** 同一个 player 表切换到新绑定，即使新旧同包也撤销先前读取的有效期。 */
    public static void syncPlayer(AccountTable table, String key) {
        var state = table.state;
        var snapshot = image(key);
        Runnable notify;
        synchronized (state) {
            if (state.account != null || state.publicOnly || state.system || state.stopping)
                throw new IllegalStateException("只有本地 player 表可以同步选包");
            var slot = state.slot(PATH);
            // 固定 player 表保留本端模块的运行态，原授权由下面的分支代次撤销。
            slot.value = new TableState.Value(snapshot, slot.value.locals());
            notify = state.advance(List.of(PATH));
        }
        notify.run();
    }
}
