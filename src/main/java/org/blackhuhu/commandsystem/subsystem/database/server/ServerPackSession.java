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
    private record Request(Target target, long start, CompletableFuture<Reply> result, UUID revision) {}
    private static final String BUILD = "";
    private final Set<Path> buildPaths = new HashSet<>();
    private boolean watchBuild;
    private UUID published;
    private org.blackhuhu.commandsystem.subsystem.backend.build_config.BuildTable observed;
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
        // 离线或上次解除绑定期间没有本会话的文件监听，重新绑定要核验磁盘现状。
        if (catalog != null && selected.key() != null && catalog.configured(selected.key()) && catalog.configPath(selected.key()) != null)
            catalog.invalidateBuild(selected.key());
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
            if (op.equals("pack.build") || op.equals("pack.unwatchBuild")) {
                if (access.preview != null || !index.configured(access.key)) throw new SecurityException();
                if (op.equals("pack.unwatchBuild")) {
                    clearBuild();
                    return;
                }
                watchBuild |= message.getBoolean("watch");
                var catalog = index;
                var future = CompletableFuture.supplyAsync(() -> {
                    try { return new Reply(catalog.clientBuild(access.key), null, 0); }
                    catch (IOException e) { throw new java.io.UncheckedIOException(e); }
                }, task -> Thread.ofVirtual().name("pack-build").start(task));
                requests.put(id, new Request(new Target(access, BUILD), System.nanoTime(), future, null));
                return;
            }
            String path = op.equals("pack.files") ? null : message.getString("path");
            if (!op.equals("pack.files")) PackIndex.validate(path, access.preview != null);
            var target = new Target(access, path);
            if (op.equals("pack.unwatch")) {
                unwatch(target);
                return;
            }
            if (!Set.of("pack.files", "pack.describe", "pack.read").contains(op)) throw new SecurityException();
            if (op.equals("pack.describe") && message.getBoolean("watch") && !watches.containsKey(target)) {
                if (watches.size() >= MAX_SUBSCRIPTIONS) throw new SecurityException();
                if (access.preview == null && index.configured(access.key)) {
                    // 只预留名额。实际范围由下面的异步描述请求核对，不能在网络主线程展开文件图。
                    watches.put(target, null);
                } else {
                    Path file = index.watch(access.key, access.root, path);
                    if (file != null) watcher.watch(file);
                    watches.put(target, file);
                }
            }
            var catalog = index;
            Version before = versions.get(target);
            if (op.equals("pack.read") && (before == null || !message.get("revision", UUID.class).equals(before.id)))
                throw new SecurityException();
            var future = CompletableFuture.supplyAsync(() -> {
                try {
                    if (op.equals("pack.files")) return new Reply(codec.builder().put("files",
                            catalog.files(access.key, access.root)).build(), null, 0);
                    if (op.equals("pack.describe") && access.preview == null && catalog.configured(access.key)) {
                        var version = catalog.clientVersion(access.key, path);
                        return new Reply(codec.builder().put("path", path).put("fileId", version.fileId())
                                .put("revision", version.revision()).put("size", version.size())
                                .put("sha256", version.sha256()).build(), null, 0);
                    }
                    byte[] bytes = catalog.read(access.key, access.root, path);
                    String hash = Hashing.sha256().hashBytes(bytes).toString();
                    if (op.equals("pack.read")) {
                        if (!hash.equals(before.hash)) {
                            if (access.preview == null) catalog.invalidateBuild(access.key);
                            throw new IllegalStateException("文件已变化");
                        }
                        return new Reply(codec.builder().put("bytes", bytes).build(), null, 0);
                    }
                    return new Reply(null, hash, bytes.length);
                } catch (IOException failure) { throw new java.io.UncheckedIOException(failure); }
            }, task -> Thread.ofVirtual().name("control-pack-file").start(task));
            requests.put(id, new Request(target, System.nanoTime(), future, op.equals("pack.read") ? before.id : null));
        } catch (RuntimeException | IOException failure) {
            com.mojang.logging.LogUtils.getLogger().debug("拒绝控制包请求 {} #{}", op, id, failure);
            reply(id, null);
        }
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
        UUID revision = watchBuild && pack.key() != null ? index.publishedRevision(pack.key()) : null;
        var table = revision == null ? null : index.serverBuild(pack.key());
        boolean remapped = observed != null && observed != table && published != null && revision != null
                && !published.equals(revision);
        observed = table;
        if (!remapped && changed.isEmpty() && notifyNextTick.isEmpty() && requests.isEmpty()) return;
        Set<Target> invalidated = new HashSet<>();
        if (remapped) {
            published = revision;
            invalidated.add(new Target(new Access(pack.key(), ControlPack.CLIENT_ROOT, null, pack.version()), BUILD));
            // 先让客户端按新表切换入口。旧入口不应在撤权后自行重新加载。
            versions.entrySet().removeIf(entry -> {
                var target = entry.getKey();
                return target.access.preview == null && !index.currentVersion(pack.key(), target.path, entry.getValue().id);
            });
        }
        if (watchBuild && pack.key() != null && !Collections.disjoint(changed,buildPaths)) {
            index.invalidateBuild(pack.key());
            invalidated.add(new Target(new Access(pack.key(), ControlPack.CLIENT_ROOT, null, pack.version()), BUILD));
        }
        if (!changed.isEmpty()) watches.forEach((target, file) -> {
            if (file == null || !changed.contains(file)) return;
            if (target.access.preview == null && index.configured(target.access.key))
                index.invalidateBuild(target.access.key);
            // Windows 替换文件时可能继承旧创建时间，以监听到的移入、移出事件判断身份。
            if (replaced.contains(file)) {
                versions.remove(target);
                if (target.access.preview == null) index.replaced(target.access.key, target.path);
            }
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
            if (invalidated.contains(request.target) || remapped && request.target.access.preview == null) {
                com.mojang.logging.LogUtils.getLogger().debug("丢弃已失效的控制包文件请求 {}", request.target);
                iterator.remove();
                reply(item.getKey(), null);
                continue;
            }
            if (!request.result.isDone() && System.nanoTime() - request.start < TIMEOUT) continue;
            iterator.remove();
            Reply result = null;
            if (request.result.isDone() && !request.result.isCompletedExceptionally()) result = request.result.join();
            if (result == null && request.result.isCompletedExceptionally()) request.result.whenComplete((ignored,error) ->
                    com.mojang.logging.LogUtils.getLogger().debug("控制包文件请求失败 {}", request.target,error));
            DataObject data = result == null ? null : result.data;
            if (data != null && BUILD.equals(request.target.path)) {
                try { acceptBuild(request.target.access, data); }
                catch (IOException | RuntimeException invalid) {
                    // 校验结束到建立监听之间也可能发生覆盖或删除，重试必须重读内容和身份。
                    index.invalidateBuild(request.target.access.key);
                    data = null;
                }
            }
            if (data != null && request.target.access.preview == null && index.configured(request.target.access.key)
                    && (data.values().containsKey("fileId") || data.values().containsKey("bytes"))) {
                var target = request.target;
                UUID id = data.values().containsKey("fileId") ? data.get("revision", UUID.class) : request.revision;
                if (!index.currentVersion(target.access.key, target.path, id)) data = null;
                else if (watches.containsKey(target) && watches.get(target) == null) {
                    try {
                        Path file = index.watchPublished(target.access.key, target.path, id);
                        if (file != null) watcher.watch(file);
                        watches.put(target, file);
                    } catch (IOException | RuntimeException error) {
                        index.invalidateBuild(target.access.key);
                        data = null;
                    }
                }
            }
            if (data == null && watches.get(request.target) == null) watches.remove(request.target);
            if (data != null && data.values().containsKey("fileId")) {
                versions.put(request.target, new Version(data.get("fileId", UUID.class),
                        data.get("revision", UUID.class), data.getString("sha256")));
            }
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

    private void acceptBuild(Access access, DataObject data) throws IOException {
        UUID revision = data.get("revision", UUID.class);
        if (!revision.equals(index.publishedRevision(access.key))) throw new IOException("公开版本已过期");
        var next = new HashSet<Path>();
        var issued = new LinkedHashMap<Target,Version>();
        for (var item : data.getList("files")) {
            var row = codec.registry().toJava(item, DataObject.class);
            String path = row.getString("path");
            var target = new Target(access, path);
            issued.put(target, new Version(row.get("fileId",UUID.class),row.get("revision",UUID.class),row.getString("sha256")));
            if (watchBuild) {
                var file = index.watchPublished(access.key, path, row.get("revision", UUID.class));
                if (file != null) next.add(file);
            }
        }
        if (watchBuild) {
            var added = new HashSet<Path>();
            try {
                for (var file : next) if (!buildPaths.contains(file)) {
                    watcher.watch(file);
                    added.add(file);
                }
            } catch (IOException | RuntimeException invalid) {
                for (var file : added) if (!watches.containsValue(file)) watcher.unwatch(file);
                throw invalid;
            }
        }
        versions.keySet().removeIf(t -> t.access.equals(access) && !issued.containsKey(t));
        versions.putAll(issued);
        if (!watchBuild) return;
        for (var old : buildPaths) if (!next.contains(old) && !watches.containsValue(old)) watcher.unwatch(old);
        published = revision;
        buildPaths.clear();
        buildPaths.addAll(next);
    }

    private void clearBuild() {
        watchBuild = false;
        published = null;
        observed = null;
        for (Path path : buildPaths) if (!watches.containsValue(path)) watcher.unwatch(path);
        buildPaths.clear();
    }

    private void unwatch(Target target) {
        notifyNextTick.remove(target);
        var old = watches.remove(target);
        if (old != null && !buildPaths.contains(old) && !watches.containsValue(old)) watcher.unwatch(old);
    }

    private void discard(UUID ticket) {
        if (ticket == null) clearBuild();
        versions.keySet().removeIf(t -> Objects.equals(ticket, t.access.preview));
        for (var target : List.copyOf(watches.keySet()))
            if (Objects.equals(ticket, target.access.preview)) unwatch(target);
        requests.values().removeIf(r -> Objects.equals(ticket, r.target.access.preview));
    }

    @Override public void close() {
        clearBuild();
        requests.clear();
        previews.clear();
        versions.clear();
        watches.clear();
        notifyNextTick.clear();
        replaced.clear();
        watcher.close();
    }
}
