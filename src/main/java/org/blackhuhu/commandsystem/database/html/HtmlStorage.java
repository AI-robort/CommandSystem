package org.blackhuhu.commandsystem.database.html;

import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlRef;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.luaRef;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.bridge.GuardedBridge;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.lua.LuaStorage;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.BiFunction;
import java.util.function.Function;

/** 页面只放在本次账号的运行态节点。共享存储不持有页面、玩家、脚本或签发令牌。 */
@ApiStatus.Internal
@Version("1.0")
@RegisterDatabase(value = HtmlStorage.KEY, side = Side.CLIENT)
public final class HtmlStorage implements DataStorage {
    public static final String KEY = "html_instance";
    private static final String PAGES = "pages";

    /** 仅交付给本地 HTML 工厂。detach 捕获本次 ID 与登记对象，旧回调不能移除新页面。 */
    public record Grant(DataHandle source, DataObject loaded, BooleanSupplier access,
                        BiFunction<String, luaRef, DataHandle> script, Runnable detach) {}

    private static final class Entry {
        final Object owner;
        HtmlRef ref;

        Entry(Object owner) { this.owner = owner; }
    }

    private static final class Pages {
        final Map<UUID, Entry> live = new HashMap<>();
        boolean stopped;

        synchronized boolean add(UUID id, Entry entry) {
            return !stopped && !entry.ref.isClosed() && live.putIfAbsent(id, entry) == null;
        }

        synchronized void remove(UUID id, Entry entry) { live.remove(id, entry); }

        DataObject destroy(UUID id, Object owner) {
            Entry entry;
            synchronized (this) {
                entry = live.get(id);
                if (entry != null && entry.owner != owner) return IssuedHandle.error("FORBIDDEN");
                if (entry != null) live.remove(id);
            }
            if (entry != null) entry.ref.close();
            return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("destroyed", entry != null));
        }

        void stop() {
            List<Entry> closing;
            synchronized (this) {
                stopped = true;
                closing = List.copyOf(live.values());
                live.clear();
            }
            closing.forEach(entry -> entry.ref.close());
        }
    }

    @Override public void load(DataNode node, DataObject initial) { node.putLocal(PAGES, new Pages()); }
    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank() || !type.isInterface()) throw new IllegalArgumentException("需要有效的键和接口");
        for (var extra : required) if (!extra.isInterface()) throw new IllegalArgumentException("需要接口类型");
        return false;
    }

    private static Pages pages(DataNode node) { return node.local(PAGES).orElseThrow().toJava(Pages.class); }

    @Override public CompletionStage<Void> stop(DataNode node) {
        pages(node).stop();
        return CompletableFuture.completedStage(null);
    }

    /** 只接受工厂内部传入的界面标识。普通申请每次 read 都会生成新的 UUID 和文件句柄。 */
    public static DataHandle issue(DataTable table, UUID gui, String sourceKey, DataObject input,
                                   Function<Grant, HtmlRef> factory) {
        if (!(table instanceof AccountTable issuer)) return table.handle(Map.of());
        var request = new Request(issuer, gui, sourceKey, input, factory);
        var storage = table.bridges(KEY, HtmlStorage.class);
        return table.handle(Map.of(
                "read", storage.watch((ignored, active, dirty) -> request.read((AccountTable) active, dirty), () -> true),
                "destroy", storage.wrap((ignored, active, data) -> request.destroy(active, data),
                        () -> true, data -> data != null && data.values().size() == 1 && data.get("id").isPresent())));
    }

    private static final class Request {
        private final Object owner = new Object();
        private final AccountTable issuer;
        private final UUID gui;
        private final String sourceKey;
        private final DataObject input;
        private final Function<Grant, HtmlRef> factory;

        Request(AccountTable issuer, UUID gui, String sourceKey, DataObject input, Function<Grant, HtmlRef> factory) {
            this.issuer = issuer;
            this.gui = gui;
            this.sourceKey = sourceKey;
            this.input = input;
            this.factory = factory;
        }

        CompletionStage<DataObject> read(AccountTable active, DirtyMarkTransfer dirty) {
            var source = issuer.issueLocal(sourceKey, input);
            if (!(source.getBridges().get("read") instanceof GuardedBridge<?> grant))
                return IssuedHandle.failure("FORBIDDEN");
            var access = active.access();
            // GuiVM 的工厂先交付空视图，文件错误可在同一个界面中修复。直接申请先验证入口。
            CompletionStage<DataObject> ready = gui == null ? source.get("read", null)
                    : CompletableFuture.completedStage(null);
            return ready.thenCombine(active.getDataNode(KEY), (reply, node) -> {
                if (reply != null && IssuedHandle.failed(reply)) return reply;
                if (!access.getAsBoolean() || !grant.authorized()) return IssuedHandle.error("REAPPLY");
                var pages = pages(node);
                var id = gui == null ? UUID.randomUUID() : gui;
                var entry = new Entry(owner);
                try {
                    entry.ref = factory.apply(new Grant(source, reply, access,
                            (path, previous) -> LuaStorage.forSnapshot(issuer, path, previous), () -> {
                        grant.onDirty(null);
                        pages.remove(id, entry);
                    }));
                } catch (IllegalArgumentException invalid) {
                    return IssuedHandle.error("INVALID_INPUT").withLocal("detail", invalid.toString());
                }
                // 在交付前注册回滚钩子。各页面只持有自己的文件桥，关闭一页不撤销其他页的订阅。
                active.afterCall(committed -> {
                    if (!committed) entry.ref.close();
                    else if (!entry.ref.isClosed()) grant.onDirty(dirty::markDirty);
                });
                if (!pages.add(id, entry)) {
                    entry.ref.close();
                    return IssuedHandle.error("REAPPLY");
                }
                return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("id", id, "ref", entry.ref));
            });
        }

        CompletionStage<DataObject> destroy(DataTable active, DataObject data) {
            UUID id;
            try {
                Object raw = data.get("id").orElseThrow().toJava(Object.class);
                if (raw instanceof UUID uuid) id = uuid;
                else if (raw instanceof String text) id = UUID.fromString(text);
                else return IssuedHandle.failure("INVALID_INPUT");
            } catch (IllegalArgumentException invalid) {
                return IssuedHandle.failure("INVALID_INPUT");
            }
            return active.getDataNode(KEY).thenApply(node -> pages(node).destroy(id, owner));
        }
    }
}
