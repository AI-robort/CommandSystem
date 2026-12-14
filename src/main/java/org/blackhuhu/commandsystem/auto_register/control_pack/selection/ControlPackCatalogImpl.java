package org.blackhuhu.commandsystem.auto_register.control_pack.selection;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.preview.ControlPackPreview;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ControlPackCatalog;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.network.database.DatabaseNetwork;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Optional;
import java.util.concurrent.CompletionStage;

@Version("1.0.0")
@RegisterDatabase(key = ControlPackCatalog.KEY, side = Side.CLIENT)
public final class ControlPackCatalogImpl implements ControlPackCatalog {
    @Override public Snapshot snapshot(DirtyMarkTransfer dirty) {
        return DatabaseNetwork.client().packs().snapshot(dirty);
    }

    @Override public CompletionStage<ControlPackPreview> openPreview(String key) {
        return DatabaseNetwork.client().openPreview(key);
    }

    @Override public void init(DataObject initial) {}
    @Override public void saveOnRelease() {}
    @Override public boolean has(String key, Class<?> type, Class<?>... also) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... also) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
}
