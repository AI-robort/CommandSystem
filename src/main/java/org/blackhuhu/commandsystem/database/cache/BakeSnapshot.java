package org.blackhuhu.commandsystem.database.cache;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.util.data_object.codec.SnapshotCodec;

/** 保留烘焙成品的原有入口。不可完整编码的本地结果不参加缓存。 */
public final class BakeSnapshot {
    private BakeSnapshot() {}

    public static byte[] encode(DataObject object) {
        return SnapshotCodec.encode(object);
    }

    public static boolean complete(DataObject object) {
        return SnapshotCodec.complete(object);
    }

    public static DataObject decode(byte[] bytes) {
        return SnapshotCodec.decode(bytes);
    }
}
