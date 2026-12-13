package org.blackhuhu.commandsystem.auto_register.construction;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.construction.ConstructionView;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.database.construction.ConstructionClient;
import org.blackhuhu.commandsystem.util.Side;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** 轻量只读入口。释放入口不会丢失本连接已同步的数据和弱监听。 */
@Version("1.0.0")
@RegisterDatabase(key = ConstructionView.KEY, side = Side.CLIENT)
public final class ConstructionViewImpl implements ConstructionView {
    private volatile ConstructionClient client;

    public void bind(ConstructionClient client) {
        this.client = Objects.requireNonNull(client, "施工数据尚未装配");
    }

    @Override public List<Site> visible(DirtyMarkTransfer dirty) { return client.visible(dirty); }
    @Override public void init(DataObject data) {}
    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
    @Override public void saveOnRelease() {}
}
