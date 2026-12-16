package org.blackhuhu.commandsystem.subsystem.database.server;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.subsystem.backend.build_config.BuildSession;
import org.blackhuhu.commandsystem.subsystem.backend.command.BackendRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.Versions;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.Tag;
import org.blackhuhu.commandsystem.subsystem.database.file_source.PackIndex;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.*;

/** 每条玩家连接一个接收桩。只在服务端主线程处理消息和发送结果，异步读取无需阻塞 tick。 */
public final class DatabaseSession implements AutoCloseable {
    private static final class Subscription {
        final String key;
        final DataObject args;
        final DirtyMarkTransfer dirty = new DirtyMarkTransfer();
        final AtomicBoolean connected = new AtomicBoolean(true);
        int pending;
        boolean active;

        Subscription(String key, DataObject args) {
            this.key = key;
            this.args = args;
        }
    }

    private record Request(long id, long watch, Subscription subscription, CompletableFuture<DataObject> result,
                           long start, ServerDatabaseRegistryImpl.Pack pack) {
        boolean expired(ServerDatabaseRegistryImpl.Pack current) {
            return pack != null && !pack.equals(current);
        }
    }

    private final ServerDatabaseRegistryImpl database;
    private final UUID player;
    private final DataObjectCodec objects;
    private final Consumer<DataObject> send;
    private final Map<Long, Subscription> subscriptions = new HashMap<>();
    private final Map<Long, Request> requests = new HashMap<>();
    private ServerDatabaseRegistryImpl.Binding binding;
    private ServerDatabaseRegistryImpl.Pack pack;
    private Tag tag;
    private PackIndex announcedPacks;
    private long lastPackRequest;
    private record Choice(long request, ServerDatabaseRegistryImpl.Binding owner, ServerDatabaseRegistryImpl.Pack pack,
                          PackIndex index, String key, CompletableFuture<Void> verified, long started) {}
    private Choice selecting;
    private BuildSession builds;
    private org.blackhuhu.commandsystem.subsystem.backend.build_config.BuildTable table;

    /** 连接和选包代次确定后调度本端模块，未选择或尚未建号时不创建账号库。 */
    public void build(BackendRegistryImpl backend) {
        if (announcedPacks == null || pack == null || pack.key() == null
                || !announcedPacks.configured(pack.key())) return;
        var next = announcedPacks.serverBuild(pack.key());
        if (builds != null && table == next) return;
        var bound = commandBinding();
        if (bound == null) return;
        if (builds == null) {
            var owner = database.forConnection(player, connected::get);
            builds = new BuildSession(Side.SERVER, Build.Scope.CONTROL_PACK, owner.cache(), owner,
                    () -> connected.get() && bound.equals(commandBinding()));
        }
        table = next;
        backend.build(builds, next);
    }
    private final ServerPackSession packFiles;
    private final AtomicBoolean connected = new AtomicBoolean(true);

    public DatabaseSession(ServerDatabaseRegistryImpl database, UUID player, DataObjectCodec objects,
                           Consumer<DataObject> send) {
        this.database = Objects.requireNonNull(database);
        this.player = Objects.requireNonNull(player);
        this.objects = Objects.requireNonNull(objects);
        this.send = Objects.requireNonNull(send);
        packFiles = new ServerPackSession(objects, send);
        database.connection(player, this, true);
    }

    private boolean refreshBinding() {
        var state = database.projection(player);
        var current = state.binding();
        boolean changed = !current.equals(binding);
        if (!changed && state.pack().equals(pack) && announcedPacks == state.index()) return false;
        if (builds != null) { builds.close(); builds = null; }
        if (changed) {
            reset();
            // 账号变化时先撤销旧授权。仅换包时保留业务订阅、在途请求和原账号标签。
            tag = null;
        }
        var next = changed ? new Tag(current.account(), current.epoch()) : tag;
        announce(next, state.pack(), state.index());
        // 发送成功才记为已同步，失败后由下次 tick 重试。
        binding = current;
        pack = state.pack();
        announcedPacks = state.index();
        packFiles.bind(next, announcedPacks, pack);
        tag = next;
        return true;
    }

    private void announce(Tag current, ServerDatabaseRegistryImpl.Pack selection, PackIndex index) {
        var packet = current.message(objects, "binding").put("packVersion", selection.version());
        if (selection.key() != null) packet.put(ControlPack.ACCOUNT_FIELD, selection.key());
        if (index != null) packet.put("packs", index.catalog());
        send.accept(packet.build());
    }

    public void receive(DataObject packet) {
        if (!connected.get()) return;
        boolean announced = refreshBinding();
        long id = 0;
        try {
            String op = packet.getString("op");
            if ("hello".equals(op)) {
                if (!announced) announce(tag, pack, announcedPacks);
                return;
            }
            if (!tag.equals(Tag.from(packet))) return;
            if ("pack.select".equals(op)) {
                long request = packet.getLong("request");
                if (request <= lastPackRequest) return;
                lastPackRequest = request;
                boolean ok = false;
                try {
                    var index = announcedPacks;
                    if (index != null && packet.get("catalog", UUID.class).equals(index.catalog().revision())
                            && packet.getLong("packVersion") == pack.version()) {
                        String key = packet.getString("key");
                        if (index.configured(key) && index.selectable(key) && selecting == null) {
                            var verified = CompletableFuture.runAsync(() -> {
                                try { index.verifyBuild(key); }
                                catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
                            }, task -> Thread.ofVirtual().name("pack-authorize").start(task));
                            selecting = new Choice(request, binding, pack, index, key, verified, System.nanoTime());
                            return;
                        }
                        if (index.configured(key)) throw new SecurityException();
                        database.choose(binding, index, key, objects.builder().build());
                        ok = true;
                    }
                } catch (SecurityException | IllegalArgumentException | java.util.NoSuchElementException denied) {
                    // 不把服务器文件路径或账号信息带回客户端。
                } catch (RuntimeException error) {
                    com.mojang.logging.LogUtils.getLogger().warn("控制包选择失败", error);
                }
                refreshBinding();
                send.accept(tag.message(objects, "pack.result").put("request", request).put("ok", ok).build());
                return;
            }
            if (op.startsWith("pack.")) {
                packFiles.receive(op, packet);
                return;
            }
            if ("cancel".equals(op)) {
                long watch = packet.getLong("subscription");
                Subscription removed = subscriptions.remove(watch);
                if (removed != null) {
                    removed.connected.set(false);
                    requests.values().removeIf(request -> request.subscription == removed);
                }
                return;
            }
            if (!"read".equals(op)) return;
            id = packet.getLong("request");
            if (id <= 0 || requests.containsKey(id)) return;
            String key = packet.getString("key");
            if (binding.account() == null || !database.isCommon(key)) {
                reject(id, "denied");
                return;
            }
            long watch = packet.getLong("subscription");
            if (watch < 0 || requests.size() >= MAX_PENDING) {
                reject(id, "invalid");
                return;
            }
            DataObject args = packet.getObject("args");
            Subscription sub = null;
            if (watch != 0) {
                if (!database.supportsWatch(key)) {
                    reject(id, "unsupported");
                    return;
                }
                sub = subscriptions.get(watch);
                if (sub == null) {
                    if (subscriptions.size() >= MAX_SUBSCRIPTIONS) {
                        reject(id, "limit");
                        return;
                    }
                    sub = new Subscription(key, args);
                    subscriptions.put(watch, sub);
                } else if (!key.equals(sub.key) || !args.values().equals(sub.args.values())) {
                    reject(id, "invalid");
                    return;
                }
                sub.pending++;
            }
            // 只捕获有效位，存储层的弱监听不能通过绑定反过来持有整个连接或订阅。
            AtomicBoolean alive = sub == null ? connected : sub.connected;
            var result = database.readCommon(binding, alive::get, key, args, sub == null ? null : sub.dirty);
            // 即使读取已完成，下一次 tick 发包之前仍可能发生换包。只固定控制包路径的选包版本。
            var selection = key.startsWith(ControlPack.KEY + ":") ? pack : null;
            requests.put(id, new Request(id, watch, sub, result.toCompletableFuture(), System.nanoTime(), selection));
        } catch (IllegalArgumentException | java.util.NoSuchElementException | ArithmeticException malformed) {
            if (id > 0) reject(id, "invalid");
        }
    }

    /** 同一连接的其他数据库投影只能跟随已经发给客户端的绑定。 */
    public Versions commandBinding() {
        if (!connected.get() || tag == null) return null;
        var current = database.projection(player);
        if (!current.binding().equals(binding) || !current.pack().equals(pack)) return null;
        return new Versions(tag.epoch(), pack.version());
    }

    public Tag announcedTag() {
        return connected.get() && tag != null && tag.account() != null ? tag : null;
    }

    public void tick() {
        if (!connected.get()) return;
        refreshBinding();
        var choice = selecting;
        if (choice != null && (choice.verified.isDone() || System.nanoTime() - choice.started >= TIMEOUT)) {
            selecting = null;
            boolean ok = false;
            if (choice.verified.isDone() && choice.index == announcedPacks && choice.owner.equals(binding)
                    && choice.pack.equals(pack) && choice.request == lastPackRequest) {
                try {
                    choice.verified.join();
                    database.choose(binding, announcedPacks, choice.key, objects.builder().build());
                    ok = true;
                } catch (RuntimeException failure) {
                    com.mojang.logging.LogUtils.getLogger().warn("无法核对控制包 {}", choice.key, failure);
                }
            }
            refreshBinding();
            send.accept(tag.message(objects, "pack.result").put("request", choice.request).put("ok", ok).build());
        }
        packFiles.tick();
        if (binding.account() == null) return;
        long now = System.nanoTime();
        var iterator = requests.values().iterator();
        while (iterator.hasNext()) {
            Request request = iterator.next();
            if (!request.expired(pack) && !request.result.isDone() && now - request.start < TIMEOUT) continue;
            iterator.remove();
            if (!binding.equals(database.current(player))) {
                refreshBinding();
                return;
            }
            finish(request);
        }
        for (var item : subscriptions.entrySet()) {
            Subscription sub = item.getValue();
            if (!sub.active || !sub.dirty.markClean()) continue;
            if (!binding.equals(database.current(player))) {
                refreshBinding();
                return;
            }
            if (database.isCommon(sub.key)) {
                send.accept(tag.message(objects, "dirty").put("subscription", item.getKey()).build());
            }
        }
    }

    private void finish(Request request) {
        Subscription sub = request.subscription;
        try {
            if (request.expired(pack)) {
                reject(request.id, "denied");
                return;
            }
            if (!request.result.isDone()) {
                reject(request.id, "timeout");
                return;
            }
            DataObject data = request.result.join();
            send.accept(tag.message(objects, "result").put("request", request.id).put("data", data).build());
            if (sub != null) sub.active = true;
        } catch (RuntimeException failure) {
            Throwable cause = failure instanceof CompletionException ? failure.getCause() : failure;
            reject(request.id, cause instanceof SecurityException ? "denied" : "failed");
        } finally {
            if (sub != null && --sub.pending == 0 && !sub.active) {
                sub.connected.set(false);
                subscriptions.remove(request.watch, sub);
            }
        }
    }

    private void reject(long request, String reason) {
        send.accept(tag.message(objects, "error").put("request", request).put("reason", reason).build());
    }

    private void reset() {
        selecting = null;
        subscriptions.values().forEach(sub -> sub.connected.set(false));
        requests.clear();
        subscriptions.clear();
    }

    @Override
    public void close() {
        if (!connected.getAndSet(false)) return;
        if (builds != null) builds.close();
        database.connection(player, this, false);
        packFiles.close();
        reset();
    }
}
