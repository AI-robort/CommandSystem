package org.blackhuhu.commandsystem.subsystem.database.client;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.Versions;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ControlPackCatalog;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.preview.ControlPackPreview;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.transfer.ControlPackTransfer;
import org.blackhuhu.commandsystem.subsystem.database.file_source.PackIndex;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ControlPackCatalog.*;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.Tag;
import org.blackhuhu.commandsystem.subsystem.database.DirtyListeners;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;
import static org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.TIMEOUT;

/** 本连接的目录和一次在途选择。只有服务端绑定消息能改变 currentKey。 */
public final class ClientPacks {
    private static final Snapshot EMPTY = new Snapshot(false, List.of(), Optional.empty());
    private final DirtyListeners listeners = new DirtyListeners();
    private final Consumer<DataObject> send;
    private final DataObjectCodec objects;
    private Snapshot snapshot = EMPTY;
    private Tag tag;
    private DataObject catalog;
    private long version, request;
    private Pending pending;

    private record Pending(String key, long id, long start, CompletableFuture<DataObject> result) {}

    ClientPacks(DataObjectCodec objects, Consumer<DataObject> send) {
        this.objects = objects;
        this.send = send;
    }

    public synchronized Versions commandBinding() {
        return tag == null ? null : new Versions(tag.epoch(), version);
    }

    public synchronized Snapshot snapshot(DirtyMarkTransfer dirty) {
        listeners.add(dirty);
        return snapshot;
    }

    public synchronized DataObject list(DirtyMarkTransfer dirty) {
        listeners.add(dirty);
        var result = objects.builder().put("ready", snapshot.ready())
                .put("entries", catalog == null ? List.of() : catalog.getList("entries"));
        snapshot.currentKey().ifPresent(key -> result.put("currentKey", key));
        return result.build();
    }

    void bind(Tag next, String key, long packVersion, DataObject packet) {
        synchronized (this) {
            boolean changed = !Objects.equals(tag, next);
            if (!changed && version > packVersion) return;
            var data = packet.get("packs").isPresent() ? DataObjectContents.readOnly(packet.getObject("packs")) : null;
            if (!changed && catalog != null && data != null && catalog.revision().equals(data.revision())
                    && snapshot.currentKey().equals(Optional.ofNullable(key)) && version == packVersion) return;
            List<Entry> entries = new ArrayList<>();
            if (data != null) for (var raw : data.getList("entries")) {
                var item = objects.builder().put("item", raw).build().getObject("item");
                entries.add(new Entry(item.getString("key"), Source.valueOf(item.getString("source")),
                        item.getBoolean("selectable"), item.getObject("manifest")));
            }
            if (changed && tag != null && tag.account() != null) cancel("账号已切换");
            // 服务端已撤销旧代全部订阅，关闭旧视图时无需再用旧版本请求退订。
            version = packVersion;
            if (changed || catalog == null || data == null || !catalog.revision().equals(data.revision())) clearViews();
            for (var transfer : List.copyOf(transfers))
                if (transfer instanceof SelectedTransfer selected && !selected.valid()) transfer.close();
            tag = next;
            catalog = data;
            snapshot = new Snapshot(data != null, List.copyOf(entries), Optional.ofNullable(key));
        }
        listeners.markDirty();
    }

    public synchronized CompletionStage<DataObject> select(String key) {
        if (tag == null || catalog == null || snapshot.entries().stream()
                .noneMatch(e -> e.key().equals(key) && e.selectable()))
            return CompletableFuture.failedFuture(new SecurityException("不可选择的控制包"));
        if (pending != null) return pending.key.equals(key) ? pending.result
                : CompletableFuture.failedFuture(new IllegalStateException("还有选包请求未结束"));
        var result = new CompletableFuture<DataObject>();
        pending = new Pending(key, ++request, System.nanoTime(), result);
        try {
            send.accept(tag.message(objects, "pack.select").put("request", request)
                    .put("packVersion", version).put("catalog", catalog.revision()).put("key", key).build());
        } catch (RuntimeException failure) {
            pending = null;
            result.completeExceptionally(failure);
        }
        return result;
    }

    synchronized void result(DataObject reply) {
        if (pending == null || reply.getLong("request") != pending.id) return;
        var call = pending;
        pending = null;
        if (reply.getBoolean("ok") && snapshot.currentKey().filter(call.key::equals).isPresent()) {
            call.result.complete(objects.builder().put("currentKey", call.key).build());
        } else call.result.completeExceptionally(new IllegalStateException("服务端未确认选包"));
    }

    synchronized void tick() {
        if (pending != null && System.nanoTime() - pending.start >= TIMEOUT) cancel("选包超时");
        for (var entry : List.copyOf(views.entrySet())) {
            if (!entry.getKey().isOpen()) {
                views.remove(entry.getKey());
                entry.getValue().close();
            }
        }
        for (var t : List.copyOf(transfers)) t.prune();
        for (var call : List.copyOf(calls.entrySet())) {
            if (System.nanoTime() - call.getValue().start >= TIMEOUT && calls.remove(call.getKey()) != null)
                call.getValue().result.completeExceptionally(new TimeoutException());
        }
    }

    private void cancel(String message) {
        var call = pending;
        pending = null;
        if (call != null) call.result.completeExceptionally(new CancellationException(message));
    }

    void reset() {
        synchronized (this) {
            tag = null;
            clearViews();
            catalog = null;
            snapshot = EMPTY;
            cancel("连接已关闭");
        }
        listeners.markDirty();
    }

    private final Map<RenderContext, View> views = new IdentityHashMap<>();
    private final Map<Long, Call> calls = new HashMap<>();
    private final Set<Transfer> transfers = new HashSet<>();

    private record Call(long start, Transfer transfer, CompletableFuture<DataObject> result) {}
    private static final class View {
        ControlPackPreview preview;
        void close() { if (preview != null) preview.close(); }
    }

    public synchronized CompletionStage<ControlPackPreview> detail(RenderContext owner, ControlPackCatalog catalog, String key) {
        var view = new View();
        var old = views.put(owner, view);
        if (old != null) old.close();
        return catalog.openPreview(key).thenApply(opened -> {
            synchronized (this) {
                if (views.get(owner) != view || !owner.isOpen()) {
                    opened.close();
                    throw new CancellationException();
                }
                view.preview = opened;
                return opened;
            }
        });
    }

    private void clearViews() {
        views.values().forEach(View::close);
        views.clear();
        for (var t : List.copyOf(transfers)) t.close();
        var previous = List.copyOf(calls.values());
        calls.clear();
        previous.forEach(c -> c.result.cancel(false));
    }

    private CompletionStage<DataObject> call(String op, DataObject args, Transfer transfer) {
        if (tag == null || catalog == null || calls.size() >= 256 || transfer != null && !transfers.contains(transfer))
            return CompletableFuture.failedFuture(new IllegalStateException("控制包传输不可用"));
        long id = ++request;
        var result = new CompletableFuture<DataObject>();
        var message = tag.message(objects, op).put("request", id).put("catalog", catalog.revision());
        if (transfer != null && transfer.preview != null) message.put("preview", transfer.preview);
        else message.put("packVersion", version);
        boolean wait = !op.equals("pack.unwatch") && !op.equals("pack.unwatchBuild") && !op.equals("pack.close");
        if (wait) calls.put(id, new Call(System.nanoTime(), transfer, result));
        try {
            send.accept(message.build().merge(args));
            if (!wait) result.complete(args);
        } catch (RuntimeException error) {
            calls.remove(id);
            result.completeExceptionally(error);
        }
        return result;
    }

    synchronized void receive(DataObject packet) {
        if (packet.getString("op").equals("pack.dirty")) {
            var id = packet.get("preview").isPresent() ? packet.get("preview", UUID.class) : null;
            if (id == null && packet.getLong("packVersion") != version) return;
            for (var t : List.copyOf(transfers)) {
                if (Objects.equals(id, t.preview)) t.changed(packet.getString("path"));
            }
        } else if (packet.getString("op").equals("pack.reply")) {
            var call = calls.remove(packet.getLong("request"));
            if (call == null) return;
            if (packet.get("data").isPresent()) call.result.complete(packet.getObject("data"));
            else call.result.completeExceptionally(new IllegalStateException("控制包文件不可用或已更新"));
        }
    }

    /** 宿主只为当前正式绑定取得公开入口表，独立预览不具备此能力。 */
    public synchronized ControlPackTransfer.Selected buildSource() {
        return new SelectedTransfer(snapshot.currentKey().orElseThrow());
    }

    synchronized ControlPackTransfer selected(String key) {
        if (snapshot.currentKey().filter(key::equals).isEmpty()
                || snapshot.entries().stream().noneMatch(e -> e.key().equals(key) && e.selectable())) return null;
        return new Transfer(null);
    }

    synchronized CompletionStage<Transfer> preview(String key) {
        return call("pack.preview", objects.builder().put("key", key).build(), null)
                .thenApply(reply -> new Transfer(reply.get("preview", UUID.class)));
    }

    private final class SelectedTransfer extends Transfer implements ControlPackTransfer.Selected {
        private final String key;
        private final long generation;
        private final Set<DirtyMarkTransfer> subscribers = Collections.newSetFromMap(new WeakHashMap<>());

        SelectedTransfer(String key) {
            super(null);
            this.key = key;
            generation = version;
        }

        private boolean valid() {
            return live() && generation == version && snapshot.currentKey().filter(key::equals).isPresent();
        }

        @Override public CompletionStage<BuildView> build(DirtyMarkTransfer dirty) {
            synchronized (ClientPacks.this) {
                if (!valid()) return CompletableFuture.failedFuture(new CancellationException());
                if (dirty != null) subscribers.add(dirty);
                return call("pack.build", objects.builder().put("watch",dirty != null).build(), this).thenApply(raw -> {
                    if (!valid()) throw new CancellationException();
                    var versions = new TreeMap<String,Version>();
                    for (var item : raw.getList("files")) {
                        var row = objects.registry().toJava(item,DataObject.class);
                        String path = row.getString("path");
                        PackIndex.validateEntry(path);
                        if (versions.put(path, new Version(row.get("fileId",UUID.class), row.get("revision",UUID.class),
                                row.getLong("size"),row.getString("sha256"))) != null) throw new IllegalArgumentException("重复的公开文件");
                    }
                    return new BuildView(raw.get("revision",UUID.class),
                            DataObjectContents.readOnly(raw.getObject("common_build")),
                            DataObjectContents.readOnly(raw.getObject("client_build")),Collections.unmodifiableMap(versions));
                });
            }
        }

        @Override void changed(String path) {
            if (path.isEmpty()) List.copyOf(subscribers).forEach(DirtyMarkTransfer::markDirty);
            else super.changed(path);
        }

        @Override public void unwatchBuild(DirtyMarkTransfer dirty) {
            synchronized (ClientPacks.this) {
                if (subscribers.remove(dirty) && subscribers.isEmpty() && valid())
                    call("pack.unwatchBuild", objects.builder().build(), this);
            }
        }

        @Override public void close() {
            synchronized (ClientPacks.this) {
                if (!live()) return;
                if (!subscribers.isEmpty() && valid()) call("pack.unwatchBuild", objects.builder().build(), this);
                super.close();
                List.copyOf(subscribers).forEach(DirtyMarkTransfer::markDirty);
                subscribers.clear();
            }
        }
    }

    class Transfer implements ControlPackTransfer {
        final UUID preview;
        final Map<String, Set<DirtyMarkTransfer>> watches = new HashMap<>();
        Transfer(UUID preview) { this.preview = preview; transfers.add(this); }
        public Scope scope() { return preview == null ? Scope.SELECTED : Scope.PREVIEW; }
        public boolean live() { return !closed; }
        private volatile boolean closed;
        public CompletionStage<List<String>> files() {
            synchronized (ClientPacks.this) {
                return call("pack.files", objects.builder().build(), this).thenApply(data -> data.getList("files")
                        .stream().map(v -> objects.builder().put("path", v).build().getString("path")).toList());
            }
        }
        public CompletionStage<Version> describe(String path, DirtyMarkTransfer dirty) {
            synchronized (ClientPacks.this) {
                PackIndex.validate(path, preview != null);
                if (dirty != null) watches.computeIfAbsent(path, k -> Collections.newSetFromMap(new WeakHashMap<>())).add(dirty);
                var args = objects.builder().put("path", path).put("watch", dirty != null).build();
                return call("pack.describe", args, this).thenApply(d -> new Version(d.get("fileId", UUID.class),
                        d.get("revision", UUID.class), d.getLong("size"), d.getString("sha256")));
            }
        }
        public CompletionStage<byte[]> read(String path, UUID revision) {
            synchronized (ClientPacks.this) {
                return call("pack.read", objects.builder().put("path", path).put("revision", revision).build(), this)
                        .thenApply(d -> d.get("bytes", byte[].class));
            }
        }
        public void unwatch(String path, DirtyMarkTransfer dirty) {
            synchronized (ClientPacks.this) {
                var marks = watches.get(path);
                if (marks != null) marks.remove(dirty);
                prune();
            }
        }
        void changed(String path) {
            var marks = watches.get(path);
            if (marks != null) List.copyOf(marks).forEach(DirtyMarkTransfer::markDirty);
        }
        void prune() {
            watches.entrySet().removeIf(item -> {
                if (!item.getValue().isEmpty()) return false;
                call("pack.unwatch", objects.builder().put("path", item.getKey()).build(), this);
                return true;
            });
        }
        public void close() {
            synchronized (ClientPacks.this) {
                if (!transfers.contains(this)) return;
                if (preview != null && tag != null) call("pack.close", objects.builder().build(), this);
                transfers.remove(this);
                closed = true;
                for (var call : List.copyOf(calls.entrySet())) {
                    if (call.getValue().transfer == this && calls.remove(call.getKey()) != null)
                        call.getValue().result.cancel(false);
                }
                var marks = new HashSet<DirtyMarkTransfer>();
                watches.values().forEach(marks::addAll);
                watches.clear();
                marks.forEach(DirtyMarkTransfer::markDirty);
            }
        }
    }
}
