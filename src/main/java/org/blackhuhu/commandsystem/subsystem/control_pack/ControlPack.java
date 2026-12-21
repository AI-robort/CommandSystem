package org.blackhuhu.commandsystem.subsystem.control_pack;

import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.subsystem.file_save.Config;
import org.blackhuhu.commandsystem.api.subsystem.file_save.ConfigWriter;
import org.blackhuhu.commandsystem.api.subsystem.file_save.RegisterFileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.util.Side;

import java.io.File;
import java.io.IOException;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** root_file 下每个账号独立的存储。表决定存档归属，索引只在本逻辑端共享。 */
@Version("1.0")
@RegisterFileModule(ControlPack.KEY)
public final class ControlPack implements FileModule, DataStorage.Parent, Config {
    public static final String KEY = "control_pack";
    static final String SELECTION = "controlPackKey";
    private PackIndex index;
    private ClientPacks client;
    private volatile String selected;

    @Override public void create(ConfigWriter writer) {
        PackDefaults.prepare(writer);
    }

    @Override public void attach(DataTable table, Predicate<String> releaseChild) {
        index = PackIndex.of(table);
        if (index.side() == Side.CLIENT) client = new ClientPacks(table);
    }

    @Override public void init(DataObject data, Runnable load) {
        index.initialize();
        if (client == null) load.run();
    }

    @Override public void load(Reader input) {
        selected = input.world().map(data -> PackBuild.text(data, SELECTION)).orElse(null);
    }

    @Override public void save(Writer output) {
        if (output.hasWorld() && selected != null) output.world(selection(selected));
    }

    private static DataObject selection(String key) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(
                key == null ? Map.of() : Map.of(SELECTION, key));
    }

    CompletionStage<DataObject> current(DirtyMarkTransfer dirty) {
        return client == null ? CompletableFuture.completedFuture(selection(selected)) : client.current(dirty);
    }

    CompletionStage<Supplier<DataObject>> select(DataObject input) {
        String key = PackBuild.text(input, SELECTION);
        if (client != null) return client.select(selection(key)).thenApply(answer -> () -> answer);
        return CompletableFuture.supplyAsync(() -> {
            var candidate = index.get(key, null);
            return () -> {
                if (candidate == null) return IssuedHandle.error("PACK_NOT_FOUND");
                selected = candidate.key();
                return selection(selected);
            };
        });
    }

    CompletionStage<DataObject> read(String feature, DirtyMarkTransfer dirty) {
        if (client == null) return read(selected, Side.SERVER, feature, dirty);
        return current(dirty).thenCompose(choice -> {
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

    CompletionStage<DataObject> readClient(String feature, DirtyMarkTransfer dirty) {
        return client == null ? read(selected, Side.CLIENT, feature, dirty) : read(feature, dirty);
    }

    private CompletionStage<DataObject> read(String key, Side side, String feature, DirtyMarkTransfer dirty) {
        if (key == null) return CompletableFuture.completedFuture(IssuedHandle.error("NO_SELECTION"));
        return CompletableFuture.supplyAsync(() -> {
            var build = index.get(key, side, dirty);
            return build == null ? IssuedHandle.error("PACK_NOT_FOUND") : build.read(side, feature, dirty);
        });
    }

    /** root_file 的本地文件接口仅能表示已选目录包。资源和跨端快照经专用读取桥交付。 */
    @Override public Optional<File> resolve(String request) {
        String key = client == null ? selected : client.knownSelection();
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

    @Override public boolean release(String key) { return false; }
    @Override public void saveOnRelease() {}
}
