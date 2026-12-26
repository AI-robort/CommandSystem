package org.blackhuhu.commandsystem.database.chunk;

import net.minecraft.server.MinecraftServer;
import net.neoforged.fml.LogicalSide;
import net.neoforged.neoforge.common.util.LogicalSidedProvider;
import net.neoforged.neoforge.server.ServerLifecycleHooks;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataBridge;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.subsystem.chunk.ChunkInfo;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.backend.chunk.ChunkCommands.Grant;
import org.blackhuhu.commandsystem.database.bridge.ChangeSignal;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.registry.RegisteredChildren;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;

import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.Function;

/** 本端可重复使用的区块存储。TerrainWorld 维护公共区块，私有视野和来源只存放在账号节点。 */
@ApiStatus.Internal
@Version("1.0")
@RegisterDatabase(ChunkInfo.HANDLE)
public final class TerrainStorage implements DataStorage {
    private static final String STATE = "terrainState";
    private MinecraftServer server;
    private Executor main;

    static final class ClientView {
        final ChangeSignal changed = new ChangeSignal();
        Set<ChunkKey> visible = Set.of();

        void replace(Set<ChunkKey> next) {
            if (next.equals(visible)) return;
            visible = next;
            changed.changed();
        }
    }

    @Override public void init(DataObject shared) {
        var side = shared.get(CHILDREN).orElseThrow().toJava(RegisteredChildren.class).side();
        if (side == Side.SERVER) {
            server = ServerLifecycleHooks.getCurrentServer();
            main = server;
        } else {
            main = LogicalSidedProvider.WORKQUEUE.get(LogicalSide.CLIENT);
        }
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank() || !type.isInterface()) throw new IllegalArgumentException("需要有效键和接口");
        for (Class<?> other : required) if (!other.isInterface()) throw new IllegalArgumentException("需要接口");
        return false;
    }

    @Override public void load(DataNode node, DataObject initial) {
        node.putLocal(STATE, node.hasWorld() ? new TerrainAccount(server, node) : new ClientView());
    }

    static TerrainAccount account(DataNode node) {
        return node.local(STATE).orElseThrow().toJava(TerrainAccount.class);
    }

    static ClientView mirror(DataNode node) {
        return node.local(STATE).orElseThrow().toJava(ClientView.class);
    }

    @Override public void start(DataNode node) { account(node).reconcile(); }

    @Override public CompletionStage<Void> stop(DataNode node) {
        return node.hasWorld() ? account(node).stop() : CompletableFuture.completedFuture(null);
    }

    private CompletionStage<DataObject> onMain(DataTable table, Function<DataNode, DataObject> action) {
        if (main == null) return IssuedHandle.failure("UNAVAILABLE");
        return table.getDataNode(ChunkInfo.HANDLE).thenApplyAsync(node -> {
            try {
                return action.apply(node);
            } catch (IllegalArgumentException | NoSuchElementException | ClassCastException invalid) {
                return IssuedHandle.error("INVALID_ARGUMENT");
            } catch (IllegalStateException stale) {
                return IssuedHandle.error("REAPPLY");
            }
        }, main);
    }

    private Set<ChunkKey> visibleKeys(DataNode node, DirtyMarkTransfer mark) {
        if (node.hasWorld()) return account(node).visible();
        var view = mirror(node);
        view.changed.watch(mark);
        return view.visible;
    }

    @RegisterDataBridge
    private CompletionStage<DataObject> visible(DataTable table, DataObject input, DirtyMarkTransfer mark) {
        return onMain(table, node -> ChunkKey.list(visibleKeys(node, mark)));
    }

    @RegisterDataBridge
    private CompletionStage<DataObject> read(DataTable table, DataObject input, DirtyMarkTransfer mark) {
        return onMain(table, node -> {
            if (input.values().size() != 3) return IssuedHandle.error("INVALID_INPUT");
            var key = ChunkKey.read(input);
            TerrainWorld.unwatch(!node.hasWorld(), mark);
            if (!visibleKeys(node, mark).contains(key)) return new org.blackhuhu.commandsystem.util.data_object.DataObject();
            var world = node.hasWorld() ? TerrainWorld.server(server, key.dimension()) : TerrainWorld.client();
            var info = world == null || !world.dimension.equals(key.dimension()) ? null : world.read(key.pos(), mark);
            var data = ChunkOrder.object(key.fields());
            data.put("visible", true);
            data.put("loaded", info != null);
            if (info != null) {
                data.put("level", info.level().name());
                data.put("revision", info.revision());
            }
            return data;
        });
    }

    /** 只有被系统指令选中的表才能获得带 Grant 的管理桥。 */
    public CompletionStage<DataObject> request(DataTable table, Grant grant, DataObject input) {
        return onMain(table, node -> {
            if (server == null || !grant.valid()) return IssuedHandle.error("FORBIDDEN");
            if (input.get("sync").map(field -> field.toJava(Boolean.class)).orElse(false)
                    && (grant.player == null || server.getPlayerList().getPlayer(grant.player) == null))
                return IssuedHandle.error("NO_RECIPIENT");
            return account(node).change((AccountTable) table, node, ChunkOrder.key(grant.key), input, grant.player);
        });
    }

    public CompletionStage<DataObject> release(DataTable table, Grant grant) {
        return onMain(table, node -> account(node).change((AccountTable) table, node, ChunkOrder.key(grant.key), null, null));
    }

    public CompletionStage<DataObject> status(DataTable table, Grant grant) {
        return onMain(table, node -> account(node).status(node, ChunkOrder.key(grant.key)));
    }
}
