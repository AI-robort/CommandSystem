package org.blackhuhu.commandsystem.database.table;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.util.data_object.codec.SnapshotCodec;

import java.util.Arrays;

/** 单个存储节点的不可变存档。模块请求读档时才解码。 */
public final class StorageSnapshot {
    private final byte[] bytes;

    public StorageSnapshot(byte[] bytes) {
        if (bytes.length == 0) throw new IllegalArgumentException("存储快照缺少正文");
        this.bytes = bytes.clone();
    }

    static StorageSnapshot capture(DataObject data) {
        var encoded = SnapshotCodec.encode(data);
        if (encoded == null) throw new IllegalStateException("存档包含无法编码的运行期引用");
        return new StorageSnapshot(encoded);
    }

    public byte[] bytes() { return bytes.clone(); }

    DataObject restore() { return SnapshotCodec.decode(bytes); }

    @Override public boolean equals(Object other) {
        return other instanceof StorageSnapshot that && Arrays.equals(bytes, that.bytes);
    }

    @Override public int hashCode() { return Arrays.hashCode(bytes); }
}
