package org.blackhuhu.commandsystem.subsystem.control_pack;

import org.blackhuhu.commandsystem.api.database.file.AccountFileModule;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.subsystem.file_save.FileRegistryImpl;
import org.blackhuhu.commandsystem.api.subsystem.file_save.Config;
import org.blackhuhu.commandsystem.api.subsystem.file_save.ConfigWriter;
import org.blackhuhu.commandsystem.api.subsystem.file_save.RegisterFileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.util.Side;

import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

/** 本端共用清单与索引。选包数据和客户端连接均从当前调用的节点取得。 */
@Version("1.0")
@RegisterFileModule(ControlPack.KEY)
public final class ControlPack implements AccountFileModule, Config {
    public static final String KEY = "control_pack";
    static final String SELECTION = "controlPackKey";
    private PackIndex index;
    private static final String CLIENT = "client";

    @Override public void create(ConfigWriter writer) {
        PackDefaults.prepare(writer);
    }

    @Override public void init(DataObject shared) {
        index = new PackIndex(shared.get(FILE_REGISTRY).orElseThrow().toJava(FileRegistryImpl.class));
        index.initialize();
    }

    @Override public void load(DataNode node, DataObject initial) {
        if (index.side() == Side.CLIENT) node.putLocal(CLIENT, new ClientPacks(node));
    }

    private ClientPacks client(DataNode node) {
        return index.side() == Side.CLIENT ? node.local(CLIENT).orElseThrow().toJava(ClientPacks.class) : null;
    }

    private static String selected(DataNode node) {
        return node.get().map(data -> PackBuild.text(data, SELECTION)).orElse(null);
    }

    private static DataObject selection(String key) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(
                key == null ? Map.of() : Map.of(SELECTION, key));
    }

    CompletionStage<DataObject> current(DataNode node, DirtyMarkTransfer dirty) {
        var client = client(node);
        return client == null ? CompletableFuture.completedFuture(selection(selected(node))) : client.current(dirty);
    }

    CompletionStage<Function<DataNode, DataObject>> select(DataNode node, DataObject input) {
        var client = client(node);
        String key = PackBuild.text(input, SELECTION);
        if (client != null) return client.select(selection(key)).thenApply(answer -> target -> answer);
        return CompletableFuture.supplyAsync(() -> {
            var candidate = index.get(key, null);
            return target -> {
                if (candidate == null) return IssuedHandle.error("PACK_NOT_FOUND");
                var choice = selection(candidate.key());
                target.put(choice);
                return choice;
            };
        });
    }

    CompletionStage<DataObject> read(DataNode node, String feature, DirtyMarkTransfer dirty) {
        var client = client(node);
        if (client == null) return read(selected(node), Side.SERVER, feature, dirty);
        return client.current(dirty).thenCompose(choice -> {
            if (IssuedHandle.failed(choice)) return CompletableFuture.completedFuture(choice);
            String key = PackBuild.text(choice, SELECTION);
            return read(key, Side.CLIENT, feature, dirty).thenCompose(local -> {
                String error = PackBuild.text(local, "errorCode");
                if ("PACK_NOT_FOUND".equals(error) || "FEATURE_NOT_FOUND".equals(error) ||
                        "FILE_NOT_FOUND".equals(error))
                    return client.fetch(feature, dirty);
                return CompletableFuture.completedFuture(local);
            });
        });
    }

    CompletionStage<DataObject> readClient(DataNode node, String feature, DirtyMarkTransfer dirty) {
        var client = client(node);
        return client == null ? read(selected(node), Side.CLIENT, feature, dirty) : read(node, feature, dirty);
    }

    private CompletionStage<DataObject> read(String key, Side side, String feature, DirtyMarkTransfer dirty) {
        if (key == null) return CompletableFuture.completedFuture(IssuedHandle.error("NO_SELECTION"));
        return CompletableFuture.supplyAsync(() -> {
            var build = index.get(key, side, dirty);
            return build == null ? IssuedHandle.error("PACK_NOT_FOUND") : build.read(side, feature, dirty);
        });
    }

    /** root_file 的本地文件接口仅能表示已选目录包。资源和跨端快照经专用读取桥交付。 */
    @Override public Optional<File> resolve(DataNode node, String request) {
        var client = client(node);
        String key = client == null ? selected(node) : client.knownSelection();
        if (key == null) return Optional.empty();
        var build = index.get(key, null);
        if (build == null || !(build.source() instanceof LocalPackSource local)) return Optional.empty();
        try {
            return Optional.of(local.relativeFile(request));
        } catch (IllegalArgumentException | IOException rejected) {
            return Optional.empty();
        }
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank() || !type.isInterface()) throw new IllegalArgumentException("需要有效的键和接口");
        for (var contract : required)
            if (!contract.isInterface()) throw new IllegalArgumentException("需要接口类型");
        return false;
    }

}
