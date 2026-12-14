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
    private record Request(Target target, long start, CompletableFuture<Reply> result) {}
    private record Reply(DataObject data, String hash, long size) {}
    private record Version(UUID identity, UUID id, String hash) {
        Version invalidate() { return new Version(identity, null, null); }
    }

    private final DataObjectCodec codec;
    private final Consumer<DataObject> send;
    private final Map<Long, Request> requests = new HashMap<>();
    private final Map<UUID, Access> previews = new HashMap<>();
    private final Set<Path> replaced = new HashSet<>();
    private final Set<Target> notifyNextTick = new HashSet<>();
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
                if (previews.size() >= 32 || !index.visible(key)) throw new SecurityException();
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
                if (tag.account() == null || pack.key() == null || !index.selectable(pack.key())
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
            if (op.equals("pack.read") && (before == null || !message.get("revision", UUID.class).equals(before.id)))
                throw new SecurityException();
            var future = CompletableFuture.supplyAsync(() -> {
                try {
                    if (op.equals("pack.files")) return new Reply(codec.builder().put("files",
                            catalog.files(access.key, access.root)).build(), null, 0);
                    byte[] bytes = catalog.read(access.key, access.root, path);
                    String hash = Hashing.sha256().hashBytes(bytes).toString();
                    if (op.equals("pack.read")) {
                        if (!hash.equals(before.hash)) throw new IllegalStateException("文件已变化");
                        return new Reply(codec.builder().put("bytes", bytes).build(), null, 0);
                    }
                    return new Reply(null, hash, bytes.length);
                } catch (IOException failure) { throw new java.io.UncheckedIOException(failure); }
            }, task -> Thread.ofVirtual().name("control-pack-file").start(task));
            requests.put(id, new Request(target, System.nanoTime(), future));
        } catch (RuntimeException | IOException failure) { reply(id, null); }
    }

    private void reply(long id, DataObject data) {
        var msg = tag.message(codec, "pack.reply").put("request", id);
        if (data != null) msg.put("data", data);
        send.accept(msg.build());
    }

    void tick() {
        if (index == null) return;
        replaced.clear();
        var changed = watcher.poll(replaced);
        if (changed.isEmpty() && notifyNextTick.isEmpty() && requests.isEmpty()) return;
        Set<Target> invalidated = changed.isEmpty() ? Set.of() : new HashSet<>();
        if (!changed.isEmpty()) watches.forEach((target, file) -> {
            if (file == null || !changed.contains(file)) return;
            // Windows 替换文件时可能继承旧创建时间，以监听到的移入、移出事件判断身份。
            if (replaced.contains(file)) versions.remove(target);
            else versions.computeIfPresent(target, (key, version) -> version.invalidate());
            invalidated.add(target);
        });
        // Windows 的一次覆盖保存可能在相邻两轮分别报告移出和移入。立即使旧版本失效，
        // 首次通知放到下一轮合并后发送，持续写入时也不会无限推迟。
        for (var target : notifyNextTick) {
            var packet = tag.message(codec, "pack.dirty").put("path", target.path)
                    .put("packVersion", target.access.version);
            if (target.access.preview != null) packet.put("preview", target.access.preview);
            send.accept(packet.build());
        }
        var iterator = requests.entrySet().iterator();
        while (iterator.hasNext()) {
            var item = iterator.next();
            var request = item.getValue();
            // 在途旧版本不得在置脏后重新获得读取凭据。
            if (invalidated.contains(request.target)) {
                iterator.remove();
                reply(item.getKey(), null);
                continue;
            }
            if (!request.result.isDone() && System.nanoTime() - request.start < TIMEOUT) continue;
            iterator.remove();
            Reply result = null;
            if (request.result.isDone() && !request.result.isCompletedExceptionally()) result = request.result.join();
            DataObject data = result == null ? null : result.data;
            if (result != null && result.hash != null) {
                if (versions.size() >= MAX_SUBSCRIPTIONS * 2 && !versions.containsKey(request.target)) {
                    // 持续监听的文件保留身份。监听数上限只有版本容量的一半。
                    versions.keySet().stream().filter(key -> !watches.containsKey(key)).findFirst().ifPresent(versions::remove);
                }
                // 在服务端主线程确定文件身份，让同一版本的并发请求共享一份读取凭据。
                String resultHash = result.hash;
                var version = versions.compute(request.target, (key, old) ->
                        old != null && resultHash.equals(old.hash) ? old : new Version(
                                old == null ? UUID.randomUUID() : old.identity, UUID.randomUUID(), resultHash));
                data = codec.builder().put("path", request.target.path).put("fileId", version.identity)
                        .put("revision", version.id).put("size", result.size).put("sha256", version.hash).build();
            }
            reply(item.getKey(), data);
        }
        if (!invalidated.isEmpty()) invalidated.removeAll(notifyNextTick);
        notifyNextTick.clear();
        notifyNextTick.addAll(invalidated);
    }

    private void unwatch(Target target) {
        notifyNextTick.remove(target);
        var old = watches.remove(target);
        if (old != null && !watches.containsValue(old)) watcher.unwatch(old);
    }

    private void discard(UUID ticket) {
        versions.keySet().removeIf(t -> Objects.equals(ticket, t.access.preview));
        for (var target : List.copyOf(watches.keySet()))
            if (Objects.equals(ticket, target.access.preview)) unwatch(target);
        requests.values().removeIf(r -> Objects.equals(ticket, r.target.access.preview));
    }

    @Override public void close() {
        requests.clear();
        previews.clear();
        versions.clear();
        watches.clear();
        notifyNextTick.clear();
        replaced.clear();
        watcher.close();
    }
}
