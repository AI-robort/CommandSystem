package org.blackhuhu.commandsystem.auto_register.control_pack.selection;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.preview.ControlPackPreview;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ControlPackCatalog;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Optional;
import java.util.concurrent.CompletionStage;

/** HTML 决定何时查看、提交。服务端复核真实连接和目录版本后回执。 */
@Version("1.0.0")
@BackendMethod(key = "control_pack", side = Side.CLIENT)
public final class ControlPackCommands implements Module {
    @Command(template = "control_pack list", side = Side.CLIENT)
    public DataObject list(DataObject args, DirtyMarkTransfer dirty) {
        return DatabaseNetwork.client().packs().list(dirty);
    }

    @Command(template = "control_pack detail <pack:string>", side = Side.CLIENT)
    public CompletionStage<DataObject> detail(RenderContext owner, DataObject args) {
        var client = DatabaseNetwork.client();
        String key = args.getString("pack");
        var catalog = client.get(ControlPackCatalog.KEY, ControlPackCatalog.class).orElseThrow();
        return client.packs().detail(owner, catalog, key).thenApply(preview -> args.toBuilder()
                .remove("pack").put("key", key).put("manifest", preview.manifest())
                .put("root", ControlPackPreview.KEY + ":" + key + "/").build());
    }

    @Command(template = "control_pack select <pack:string>", side = Side.CLIENT)
    public CompletionStage<DataObject> select(DataObject args) {
        return DatabaseNetwork.client().packs().select(args.getString("pack"));
    }

    @Override public void init(DataObject initial) {}
    @Override public void saveOnRelease() {}
    @Override public boolean has(String key, Class<?> type, Class<?>... also) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... also) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
}
