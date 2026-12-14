package org.blackhuhu.commandsystem.subsystem.database.server;

import com.google.common.hash.Hashing;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.preview.ControlPackPreview;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.Tag;
import org.blackhuhu.commandsystem.subsystem.database.file_source.PackIndex;
import org.blackhuhu.commandsystem.util.infrastructure.file_watch.FileWatcherImpl;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.*;

/** 由已验证的 DatabaseSession 持有。请求从固定授权根取路径，客户端不能传入磁盘地址。 */
final class ServerPackSession implements AutoCloseable {
    private record Access(String key, String root, UUID preview, long version) {}
    private record Target(Access access, String path) {}
    private record Request(Access access, long start, CompletableFuture<DataObject> result) {}
    private record Version(UUID identity, UUID id, String hash) {}

    private final DataObjectCodec codec;
    private final Consumer<DataObject> send;
    private final Map<Long, Request> requests = new HashMap<>();
    private final Map<UUID, Access> previews = new HashMap<>();
    private final Map<Target, Path> watches = new HashMap<>();
    private final Map<Target, Version> versions = new LinkedHashMap<>();
    private FileWatcherImpl watcher = new FileWatcherImpl();
    private Tag tag;
    private PackIndex index;
    private ServerDatabaseRegistryImpl.Pack pack;

    ServerPackSession(DataObjectCodec codec, Consumer<DataObject> send) {
        this.codec = codec;
        this.send = send;
    }

    void bind(Tag next, PackIndex catalog, ServerDatabaseRegistryImpl.Pack selected) {
        if (!next.equals(tag) || index != catalog) {
            close();
            watcher = new FileWatcherImpl();
        } else if (!selected.equals(pack)) {
            discard(null);
        }
        tag = next;
        pack = selected;
        index = catalog;
    }

    void receive(String op, DataObject message) {
        long id = message.getLong("request");
        if (id <= 0 || requests.containsKey(id)) return;
        try {
            if (index == null || !index.catalog().revision().equals(message.get("catalog", UUID.class))
                    || requests.size() >= MAX_PENDING) throw new SecurityException();
            if (op.equals("pack.preview")) {
                String key = message.getString("key");
                if (previews.size() >= 32 || !index.contains(key)) throw new SecurityException();
                var ticket = UUID.randomUUID();
                previews.put(ticket, new Access(key, ControlPackPreview.ROOT, ticket, 0));
                reply(id, codec.builder().put("preview", ticket).build());
                return;
            }
            Access access;
            if (message.get("preview").isPresent()) {
                var ticket = message.get("preview", UUID.class);
                access = previews.get(ticket);
                if (access == null) throw new SecurityException();
                if (op.equals("pack.close")) {
                    previews.remove(ticket);
                    discard(ticket);
                    return;
                }
            } else {
                if (tag.account() == null || pack.key() == null || !index.contains(pack.key())
                        || pack.version() != message.getLong("packVersion")) throw new SecurityException();
                access = new Access(pack.key(), ControlPack.CLIENT_ROOT, null, pack.version());
            }
            String path = op.equals("pack.files") ? "" : message.getString("path");
            if (!op.equals("pack.files")) PackIndex.validate(path, access.preview != null);
            var target = new Target(access, path);
            if (op.equals("pack.unwatch")) {
                unwatch(target);
                return;
            }
            if (!Set.of("pack.files", "pack.describe", "pack.read").contains(op)) throw new SecurityException();
            if (op.equals("pack.describe") && message.getBoolean("watch") && !watches.containsKey(target)) {
                if (watches.size() >= MAX_SUBSCRIPTIONS) throw new SecurityException();
                Path file = index.watch(access.key, access.root, path);
                if (file != null) watcher.watch(file);
                watches.put(target, file);
            }
            var catalog = index;
            Version before = versions.get(target);
            if (op.equals("pack.read") && (before == null || !before.id.equals(message.get("revision", UUID.class))))
                throw new SecurityException();
            var future = CompletableFuture.supplyAsync(() -> {
                try {
                    if (op.equals("pack.files")) return codec.builder().put("files",
                            catalog.files(access.key, access.root)).build();
                    byte[] bytes = catalog.read(access.key, access.root, path);
                    String hash = Hashing.sha256().hashBytes(bytes).toString();
                    if (op.equals("pack.read")) {
                        if (!hash.equals(before.hash)) throw new IllegalStateException("文件已变化");
                        return codec.builder().put("bytes", bytes).build();
                    }
                    var version = before != null && hash.equals(before.hash) ? before
                            : new Version(before == null ? UUID.randomUUID() : before.identity, UUID.randomUUID(), hash);
                    return codec.builder().put("path", path).put("fileId", version.identity).put("revision", version.id)
                            .put("size", (long) bytes.length).put("sha256", hash).build();
                } catch (IOException failure) { throw new java.io.UncheckedIOException(failure); }
            }, task -> Thread.ofVirtual().name("control-pack-file").start(task));
            requests.put(id, new Request(access, System.nanoTime(), future));
        } catch (RuntimeException | IOException failure) { reply(id, null); }
    }

    private void reply(long id, DataObject data) {
        var msg = tag.message(codec, "pack.reply").put("request", id);
        if (data != null) msg.put("data", data);
        send.accept(msg.build());
    }

    void tick() {
        if (index == null) return;
        var changed = watcher.poll();
        if (!changed.isEmpty()) watches.forEach((target, file) -> {
            if (file == null || !changed.contains(file)) return;
            versions.remove(target);
            var packet = tag.message(codec, "pack.dirty").put("path", target.path)
                    .put("packVersion", target.access.version);
            if (target.access.preview != null) packet.put("preview", target.access.preview);
            send.accept(packet.build());
        });
        var iterator = requests.entrySet().iterator();
        while (iterator.hasNext()) {
            var item = iterator.next();
            var request = item.getValue();
            if (!request.result.isDone() && System.nanoTime() - request.start < TIMEOUT) continue;
            iterator.remove();
            DataObject data = null;
            if (request.result.isDone() && !request.result.isCompletedExceptionally()) {
                data = request.result.join();
                if (data.get("revision").isPresent()) {
                    var key = new Target(request.access, data.getString("path"));
                    if (versions.size() >= MAX_SUBSCRIPTIONS * 2) versions.remove(versions.keySet().iterator().next());
                    versions.put(key, new Version(data.get("fileId", UUID.class), data.get("revision", UUID.class),
                            data.getString("sha256")));
                }
            }
            reply(item.getKey(), data);
        }
    }

    private void unwatch(Target target) {
        var old = watches.remove(target);
        if (old != null && !watches.containsValue(old)) watcher.unwatch(old);
    }

    private void discard(UUID ticket) {
        versions.keySet().removeIf(t -> Objects.equals(ticket, t.access.preview));
        for (var target : List.copyOf(watches.keySet()))
            if (Objects.equals(ticket, target.access.preview)) unwatch(target);
        requests.values().removeIf(r -> Objects.equals(ticket, r.access.preview));
    }

    @Override public void close() {
        requests.clear();
        previews.clear();
        versions.clear();
        watches.clear();
        watcher.close();
    }
}
