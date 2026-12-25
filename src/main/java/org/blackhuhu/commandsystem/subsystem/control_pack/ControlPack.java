package org.blackhuhu.commandsystem.subsystem.control_pack;

import org.blackhuhu.commandsystem.api.database.file.AccountFileModule;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.subsystem.file_save.Config;
import org.blackhuhu.commandsystem.api.subsystem.file_save.ConfigWriter;
import org.blackhuhu.commandsystem.api.subsystem.file_save.RegisterFileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.file.BuildReaderImpl;
import org.blackhuhu.commandsystem.database.registry.RegisteredChildren;
import org.blackhuhu.commandsystem.util.Side;

import java.io.File;
import java.io.IOException;
import java.util.Optional;

/** 每端只保留公共清单和来源。账号已有的选择只在读取时从当前节点取得。 */
@Version("1.0")
@RegisterFileModule(ControlPack.KEY)
public final class ControlPack implements AccountFileModule, Config {
    public static final String KEY = "control_pack";
    public static final String SELECTION = "controlPackKey";
    static final String REMOTE = "clientPacks";
    private PackIndex index;
    private BuildReaderImpl builds;
    private Side side;

    @Override public void init(DataObject shared) {
        side = shared.get(CHILDREN).orElseThrow().toJava(RegisteredChildren.class).side();
        builds = shared.get(BUILD_READER).orElseThrow().toJava(BuildReaderImpl.class);
        index = new PackIndex(side, builds);
    }

    @Override public void load(DataNode node, DataObject initial) {
        if (side == Side.CLIENT && !node.isSystem()) node.putLocal(REMOTE, new ClientPacks());
    }

    @Override public void create(ConfigWriter writer) {
        var sources = builds.sources();
        if (sources == null || writer.side() != side) throw new IllegalStateException("本端文件服务未就绪");
        var defaults = PackDefaults.prepare(writer, sources);
        index.replace(sources, defaults);
    }

    static String selected(DataNode node) {
        var value = node.get().flatMap(data -> data.get(SELECTION))
                .filter(field -> !field.current().isNull()).map(field -> field.toJava(Object.class)).orElse(null);
        return value instanceof String key && !key.isBlank() ? key : null;
    }

    PackIndex.Scan snapshot() { return index.snapshot(); }
    void watchMissing(String key, DirtyMarkTransfer mark) { index.watchMissing(key, mark); }
    BuildReaderImpl builds() { return builds; }
    Side side() { return side; }

    @Override public Optional<File> resolve(DataNode node, String request) {
        String key = selected(node);
        if (key == null) return Optional.empty();
        var scan = snapshot();
        var selected = scan == null ? null : scan.get(key);
        if (selected == null || !(selected.pack.source() instanceof LocalPackSource local)) return Optional.empty();
        try {
            var file = local.relativeFile(request);
            return selected.live() ? Optional.of(file) : Optional.empty();
        } catch (IOException | IllegalArgumentException | SecurityException invalid) {
            return Optional.empty();
        }
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank() || !type.isInterface()) throw new IllegalArgumentException("需要有效的键和接口");
        for (var contract : required)
            if (!contract.isInterface()) throw new IllegalArgumentException("需要接口类型");
        return false;
    }

    @Override public void saveOnRelease() { index.close(); }
}
