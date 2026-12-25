package org.blackhuhu.commandsystem.subsystem.control_pack;

import com.google.common.hash.Hashing;
import org.blackhuhu.commandsystem.api.subsystem.control_pack.PackSource;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.file_save.defaults.BuildFiles;
import org.blackhuhu.commandsystem.util.data_object.codec.SnapshotCodec;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

/** 一份完整且不可追加的客户端入口。文件网只能在这份快照中解析相对引用。 */
final class RemotePackSource implements PackSource {
    private static final String FORMAT = "control-pack/client/1";
    private final DataObject files;
    private final String digest;
    private final ChangeSignal changes;
    final String entry;
    final boolean graph;

    static String partition(UUID account, String pack, String feature) {
        return Hashing.sha256().hashString(FORMAT + "\0" + account + "\0" + pack + "\0" + feature,
                StandardCharsets.UTF_8).toString();
    }

    static String digest(byte[] bytes) { return Hashing.sha256().hashBytes(bytes).toString(); }

    static int maxBytes() { return DataObjectTypeRegister.shared().limits().valueBytes(); }

    static String text(DataObject data, String field) {
        return data.get(field).orElseThrow().toJava(String.class);
    }

    static boolean allowed(String path) {
        return BuildFiles.relativeFile(path) && !path.substring(path.lastIndexOf('/') + 1).equalsIgnoreCase("build.json");
    }

    /** 固定写入顺序。只编码读取器的数据，别名、父子关系和专用节点由客户端重新构造。 */
    static byte[] encode(PackBuild pack, String feature, String entry, boolean graph, Map<String, DataObject> files) {
        var image = new org.blackhuhu.commandsystem.util.data_object.DataObject();
        image.put("format", FORMAT);
        image.put("pack", pack.key());
        image.put("feature", feature);
        image.put("version", pack.version());
        image.put("entry", entry);
        image.put("graph", graph);
        image.put("files", new org.blackhuhu.commandsystem.util.data_object.DataObject(files));
        return SnapshotCodec.encode(image);
    }

    RemotePackSource(byte[] encoded, String digest, String pack, String feature, ChangeSignal changes) {
        if (encoded.length == 0 || encoded.length > maxBytes() || !digest(encoded).equals(digest))
            throw new IllegalArgumentException("控制包快照摘要错误");
        var image = SnapshotCodec.decode(encoded);
        if (!FORMAT.equals(text(image, "format")) || !pack.equals(text(image, "pack"))
                || !feature.equals(text(image, "feature")) || text(image, "version").isBlank())
            throw new IllegalArgumentException("控制包快照与当前选择不匹配");
        this.digest = digest;
        this.changes = changes;
        entry = text(image, "entry");
        graph = image.get("graph").orElseThrow().toJava(Boolean.class);
        files = image.get("files").orElseThrow().toJava(DataObject.class);
        if (files.get(entry).isEmpty() || !graph && files.values().size() != 1)
            throw new IllegalArgumentException("快照缺少入口或包含无关文件");
        files.values().forEach((path, data) -> {
            if (!allowed(path) || !(data.toJava(Object.class) instanceof DataObject))
                throw new IllegalArgumentException("非法的包内文件");
        });
    }

    @Override public String address(String path) { return "remote:" + digest + "/" + path; }

    @Override public DataObject read(String path, DirtyMarkTransfer dirty) {
        if (dirty != null) changes.watch(dirty);
        return files.get(path).map(value -> value.toJava(DataObject.class).copy())
                .orElseGet(() -> IssuedHandle.error("INCOMPLETE_SNAPSHOT"));
    }
}
