package org.blackhuhu.commandsystem.api;

import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.database.DirtyListeners;
import org.blackhuhu.commandsystem.subsystem.database.client.ClientDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.server.DatabaseSession;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;

import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry.CONTROL_PACK_KEY;

/** 验证服务端账号隔离、惰性实例和经过对象编解码的双向订阅。无需启动游戏。 */
public final class DatabaseCheck {
    private static final DataObjectCodec CODEC = DataObjectTypeRegister.builtins().create();
    private static final DataObject EMPTY = CODEC.builder().build();
    private static final AtomicInteger CREATED = new AtomicInteger();

    private static final class Role implements Module {
        final int id = CREATED.incrementAndGet();
        final CompletableFuture<DataObject> pending = new CompletableFuture<>();
        final DirtyListeners healthChanges = new DirtyListeners();
        final DirtyListeners armorChanges = new DirtyListeners();
        CompletableFuture<DataObject> armorResult;
        DataObject initial;
        int health = 100;

        @Override public void init(DataObject data) { initial = data; }
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
        @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
        @Override public boolean release(String key) { return false; }
        @Override public void saveOnRelease() {}

        DataObject identity(DataObject args) {
            check(initial != null, "读取前必须执行 init");
            return args.with("instance", id);
        }

        DataObject health(DataObject args, DirtyMarkTransfer dirty) {
            if (dirty != null) healthChanges.add(dirty);
            return identity(args).with("health", health);
        }

        CompletionStage<DataObject> armor(DataObject args, DirtyMarkTransfer dirty) {
            if (dirty != null) armorChanges.add(dirty);
            return armorResult == null ? CompletableFuture.completedFuture(identity(args)) : armorResult;
        }

        CompletionStage<DataObject> waitForUpdate(DataObject args) { return pending; }

        void changeHealth(int value) {
            health = value;
            healthChanges.markDirty();
        }
    }

    private static void register(DatabaseRegistry database) {
        database.registerDatabaseMethod("role", new ModuleHandle<>(Role.class));
        database.registerDataGetter("role.id", "role", Role::identity);
        database.registerDataGetter("role.health", "role", Role::health);
        database.registerAsyncDataGetter("role.armor", "role", Role::armor);
        database.registerAsyncDataGetter("role.wait", "role", Role::waitForUpdate);
        database.init(EMPTY);
    }

    private static Role role(DatabaseRegistry database) {
        return (Role) database.get("role", Module.class).orElseThrow();
    }

    private static DataObject account(UUID player, UUID id) {
        return EMPTY.with("playerId", player).with("accountId", id);
    }

    public static void main(String[] args) {
        localReads();
        accounts();
        network();
        packSelections();
        duringFirstRead();
        unsubscribe();
        System.out.println("DatabaseCheck OK");
    }

    private static void localReads() {
        int before = CREATED.get();
        var client = new ClientDatabaseRegistryImpl(CODEC, message -> {
            throw new AssertionError("本地读取不发送网络请求");
        });
        register(client);
        var dirty = new DirtyMarkTransfer();
        check(!dirty.isDirty() && !dirty.markClean(), "新标记应为净");
        reject(UnsupportedOperationException.class, () -> result(client.read("role.id", EMPTY, dirty)));
        check(CREATED.get() == before, "不支持监听时无需创建实例");
        int retired = result(client.read("role.id", EMPTY)).getInt("instance");
        check(client.release("role"), "无订阅且空闲的实例应可释放");
        var snapshot = result(client.read("role.health", EMPTY, dirty));
        Role role = role(client);
        check(snapshot.getInt("instance") == role.id && role.id != retired, "释放后的 get 与 read 应共用重建的实例");
        result(client.read("role.health", EMPTY, dirty));
        check(role.healthChanges.size() == 1, "重复登记同一标记应去重");
        role.changeHealth(90);
        role.changeHealth(75);
        check(!client.release("role"), "仍有本地订阅时不能释放实例");
        result(client.read("role.armor", EMPTY, dirty));
        check(dirty.isDirty() && dirty.isDirty() && dirty.markClean() && !dirty.markClean(),
                "连续置脏合并，读取与查询不置净");
        role.armorChanges.markDirty();
        check(dirty.markClean(), "标记已经脏时也应登记其他目标");
        check(result(client.read("role.health", EMPTY)).getInt("health") == 75, "普通读取取得最新快照");
        role.changeHealth(60);
        check(dirty.markClean(), "置净和普通读取不取消监听");
        var later = new DirtyMarkTransfer();
        role.armorResult = new CompletableFuture<>();
        var firstRead = client.read("role.armor", EMPTY, later);
        role.armorChanges.markDirty();
        role.armorResult.complete(EMPTY);
        result(firstRead);
        check(later.markClean(), "取得快照到首次异步交付之间的变化不能漏报");
        var failed = new DirtyMarkTransfer();
        role.armorResult = new CompletableFuture<>();
        var failedRead = client.read("role.armor", EMPTY, failed);
        role.armorResult.completeExceptionally(new IllegalStateException("读取失败"));
        reject(IllegalStateException.class, () -> result(failedRead));
        role.armorChanges.markDirty();
        check(!failed.isDirty() && later.markClean(), "失败的读取不能新增监听，也不能取消先前成功的监听");
        client.disconnect();
        check(role(client) == role, "断开远端连接应保留客户端的本地存储");
        role.armorChanges.markDirty();
        check(later.markClean(), "客户端本地监听不依赖网络连接");
        client.close();
    }

    private static void accounts() {
        var server = new ServerDatabaseRegistryImpl();
        int before = CREATED.get();
        register(server);
        UUID player = UUID.randomUUID(), other = UUID.randomUUID();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        DataObject first = account(player, a);
        check(server.accountByPlayer(player).isEmpty() && server.storageByAccount(a).isEmpty(), "未登记应返回空");
        reject(SecurityException.class, () -> role(server));
        reject(SecurityException.class, () -> result(server.read("role.id", EMPTY)));
        reject(IllegalArgumentException.class, () -> server.putAccount(a, first.without("playerId")));
        reject(IllegalArgumentException.class, () -> server.putAccount(b, first));
        check(server.account(a).isEmpty() && server.accountByPlayer(player).isEmpty(), "写入失败应保留两个索引");
        server.putAccount(a, first);
        server.putAccount(b, account(player, b));
        check(server.account(a).orElseThrow() == first && server.accountByPlayer(player).orElseThrow() == first,
                "新建第二个账号不切号，两个索引仍指向同一份资料");
        reject(IllegalArgumentException.class, () -> server.putAccount(a, account(other, a)));
        reject(IllegalArgumentException.class, () -> server.bindAccount(other, a));
        var bound = server.forPlayer(player);
        var byPlayer = server.storageByPlayer(player).orElseThrow();
        var byAccount = server.storageByAccount(a).orElseThrow();
        check(byPlayer.has("role", Module.class) && !byPlayer.release("role"), "仅查类型或尝试释放不实例化");
        check(byAccount.get("role", Runnable.class).isEmpty(), "接口不匹配时返回空");
        var initial = EMPTY.with("generation", 2);
        server.init(initial);
        check(CREATED.get() == before, "登记、建号、查索引和刷新不得提前加载存储");
        var parallel = IntStream.range(0, 12).mapToObj(index -> CompletableFuture.supplyAsync(
                () -> role(index % 2 == 0 ? byPlayer : byAccount))).toList();
        Role original = role(bound);
        for (var query : parallel) check(result(query) == original, "并发首次访问必须复用同一个账号实例");
        check(CREATED.get() == before + 1 && original.initial.getInt("generation") == 2, "首次构造要使用最新快照");
        var updated = first.with("title", "更新资料");
        server.putAccount(a, updated);
        server.bindAccount(player, a);
        check(bound.account() == updated && server.accountByPlayer(player).orElseThrow() == updated
                && role(bound) == original, "刷新资料和重复选中当前账号不会使绑定或存储失效");
        check(result(bound.read("role.id", EMPTY)).values().size() == 1, "读取函数的业务参数不含账号资料");
        var waiting = bound.read("role.wait", EMPTY);
        var oldMark = new DirtyMarkTransfer();
        result(bound.read("role.health", EMPTY, oldMark));
        check(!bound.release("role"), "异步读取未完成时禁止释放实例");
        server.bindAccount(player, b);
        Role next = role(server.forPlayer(player));
        check(next != original && next == role(server.storageByAccount(b).orElseThrow()), "切换到账号自己的独立存储");
        server.putAccount(a, updated.with("title", "更新旧账号"));
        check(server.accountByPlayer(player).orElseThrow() == server.account(b).orElseThrow(), "更新旧账号不影响当前绑定");
        reject(SecurityException.class, () -> role(byPlayer));
        server.bindAccount(player, a);
        original.changeHealth(25);
        check(!oldMark.isDirty(), "旧绑定的监听在切回原账号后仍须失效");
        original.pending.complete(EMPTY);
        reject(SecurityException.class, () -> result(waiting));
        reject(SecurityException.class, bound::account);
        check(role(server.forPlayer(player)) == original, "切回原账号仍使用原实例，旧绑定不会复活");
        server.close();
    }

    /** 以两个字节队列模拟每条连接的双向通道，避免依赖同 JVM 下的 Java 对象身份。 */
    private static final class Link {
        final ArrayDeque<byte[]> toServer = new ArrayDeque<>();
        final ArrayDeque<byte[]> toClient = new ArrayDeque<>();
        final ClientDatabaseRegistryImpl client;
        final DatabaseSession session;

        Link(ServerDatabaseRegistryImpl server, UUID player) {
            client = new ClientDatabaseRegistryImpl(CODEC, packet -> toServer.add(CODEC.encode(packet)));
            session = new DatabaseSession(server, player, CODEC, packet -> toClient.add(CODEC.encode(packet)));
            client.registerProxy("role.health", true);
            client.registerProxy("role.armor", true);
            client.registerProxy("role.wait", false);
            client.registerProxy("role.id", false);
            client.init(EMPTY);
            pump();
        }

        void pump() {
            for (int i = 0; i < 4; i++) {
                client.tick();
                while (!toServer.isEmpty()) session.receive(CODEC.decode(toServer.remove()));
                session.tick();
                while (!toClient.isEmpty()) client.receive(CODEC.decode(toClient.remove()));
            }
        }

        DataObject read(DirtyMarkTransfer dirty) {
            var future = client.read("role.health", EMPTY, dirty);
            pump();
            return result(future);
        }
    }

    private static void network() {
        var server = new ServerDatabaseRegistryImpl();
        register(server);
        server.exposeCommon("role.health");
        server.exposeCommon("role.wait");
        UUID player = UUID.randomUUID(), a = UUID.randomUUID(), b = UUID.randomUUID();
        server.putAccount(a, account(player, a));
        server.putAccount(b, account(player, b));
        var link = new Link(server, player);
        int before = CREATED.get();
        var forbidden = link.client.read("role.id", EMPTY);
        link.pump();
        reject(SecurityException.class, () -> result(forbidden));
        check(CREATED.get() == before, "客户端伪造的代理不能加载私有存储");
        var dirty = new DirtyMarkTransfer();
        check(link.read(dirty).getInt("health") == 100 && !dirty.isDirty(), "首次读取并建立订阅");
        Role first = role(server.forPlayer(player));
        link.read(dirty);
        check(first.healthChanges.size() == 1, "重复读取不重复建立远端订阅");
        first.changeHealth(90);
        first.changeHealth(70);
        check(!dirty.isDirty(), "远端置脏不能直接操作本地对象");
        link.session.tick();
        check(link.toClient.size() == 1 && "dirty".equals(CODEC.decode(link.toClient.getFirst()).getString("op")),
                "同一轮的多次变更只发一个信号");
        link.pump();
        check(dirty.markClean() && link.read(null).getInt("health") == 70, "收到远端通知后按需取回最新值");
        first.changeHealth(55);
        link.pump();
        check(dirty.markClean(), "跨端订阅在第一次通知后继续有效");
        var pending = link.client.read("role.wait", EMPTY);
        link.pump();
        check(!pending.toCompletableFuture().isDone(), "异步请求尚未交付");
        server.bindAccount(player, b);
        link.pump();
        first.pending.complete(EMPTY);
        first.changeHealth(25);
        link.pump();
        rejectStale(pending);
        check(!dirty.isDirty() && link.read(dirty).getInt("health") == 100, "切号后丢弃旧通知并读取新账号");
        Role second = role(server.forPlayer(player));
        second.changeHealth(75);
        link.pump();
        check(dirty.markClean(), "切号后可建立新订阅");
        var interrupted = link.client.read("role.wait", EMPTY);
        link.pump();
        link.client.disconnect();
        link.session.close();
        rejectStale(interrupted);
        second.pending.complete(EMPTY);
        check(link.toClient.isEmpty(), "断连后异步结果不能再发送给原连接");
        check(server.forPlayer(player).release("role"), "断开后服务端立即解除订阅占用");
        link.client.close();
        server.close();
    }

    private static void packSelections() {
        var server = new ServerDatabaseRegistryImpl();
        register(server);
        server.exposeCommon("role.health");
        server.exposeCommon("role.wait");
        UUID player = UUID.randomUUID(), a = UUID.randomUUID(), b = UUID.randomUUID();
        var link = new Link(server, player);
        var client = link.client;
        check(server.accountTag(player) == null && client.accountTag() == null, "无账号时不发布有效标签");
        reject(SecurityException.class, client::packSelection);
        var profile = account(player, a);
        reject(IllegalArgumentException.class, () -> server.putAccount(a, profile.with(CONTROL_PACK_KEY, "  ")));
        reject(IllegalArgumentException.class, () -> server.putAccount(a, profile.with(CONTROL_PACK_KEY, 7)));
        reject(IllegalArgumentException.class, () -> server.putAccount(a, profile.toBuilder().putNull(CONTROL_PACK_KEY).build()));
        check(server.account(a).isEmpty() && server.accountTag(player) == null, "选包校验失败不能写入索引或绑定");
        server.putAccount(a, profile);
        server.putAccount(b, account(player, b).with(CONTROL_PACK_KEY, "custom.second"));
        link.pump();
        var bound = (ServerDatabaseRegistryImpl) server.forPlayer(player);
        var tag = client.accountTag();
        check(tag != null && tag.equals(server.accountTag(player)), "首个绑定应与服务端一致");
        reject(IllegalStateException.class, client::packSelection);
        reject(IllegalStateException.class, bound::packSelection);

        var selected = profile.with(CONTROL_PACK_KEY, "custom.first");
        server.putAccount(a, selected);
        link.pump();
        var local = client.packSelection();
        var remote = bound.packSelection();
        var localDirty = new DirtyMarkTransfer();
        var remoteDirty = new DirtyMarkTransfer();
        check(local.key().equals("custom.first") && remote.key().equals(local.key())
                && local.watch(localDirty) && remote.watch(remoteDirty), "两端监听各自的选包周期");
        server.putAccount(a, selected.with("level", 2));
        server.putAccount(b, account(player, b).with(CONTROL_PACK_KEY, "custom.other"));
        link.session.tick();
        check(link.toClient.isEmpty() && !localDirty.isDirty() && !remoteDirty.isDirty()
                && bound.packSelection().identity() == remote.identity() && client.packSelection().identity() == local.identity(),
                "同包资料更新和非当前账号修改不得影响当前选择");

        var health = new DirtyMarkTransfer();
        link.read(health);
        var pending = client.read("role.wait", EMPTY);
        link.pump();
        server.putAccount(a, selected.with(CONTROL_PACK_KEY, "custom.middle"));
        link.session.tick();
        byte[] late = link.toClient.remove();
        server.putAccount(a, selected);
        link.session.tick();
        var newest = CODEC.decode(link.toClient.remove());
        check(!remote.valid() && remoteDirty.markClean() && !remote.watch(null) && local.valid(),
                "服务端撤销旧选择，客户端在收到更新前仍持有本地选择");
        reject(SecurityException.class, remote::check);
        client.receive(newest);
        var next = client.packSelection();
        check(!local.valid() && localDirty.markClean() && next.valid() && next.identity() != local.identity()
                && next.key().equals(local.key()) && client.accountTag() == tag && server.accountTag(player).equals(tag),
                "跳过中间版本切回同名包，旧读取仍失效且不切号");
        client.receive(CODEC.decode(late));
        client.receive(newest);
        client.receive(newest.with("accountId", b).with("controlPackVersion", 999L));
        check(next.valid() && next.identity() == client.packSelection().identity() && !localDirty.isDirty(),
                "旧选包响应、重发或同一 epoch 的错误账号不能覆盖当前选择");
        role(bound).changeHealth(62);
        role(bound).pending.complete(EMPTY.with("ok", true));
        link.pump();
        check(health.markClean() && result(pending).getBoolean("ok"), "换包不能打断无关的订阅和在途请求");

        var serverNext = bound.packSelection();
        check(next.watch(localDirty) && serverNext.watch(remoteDirty), "换包后可重新监听");
        server.bindAccount(player, b);
        link.pump();
        client.receive(newest.with("controlPackVersion", 999L));
        check(!next.valid() && !serverNext.valid() && remoteDirty.markClean() && localDirty.markClean()
                && client.accountTag() != tag && client.packSelection().key().equals("custom.other"),
                "切号同时交付目标账号的包键，旧绑定的高版本消息也必须丢弃");
        reject(SecurityException.class, bound::packSelection);
        var previous = client.packSelection();
        server.putAccount(b, account(player, b));
        link.pump();
        check(!previous.valid() && client.accountTag().account().equals(b), "取消选包保持原绑定");
        reject(IllegalStateException.class, client::packSelection);

        server.bindAccount(player, a);
        link.pump();
        var beforeDisconnect = client.packSelection();
        var beforeTag = client.accountTag();
        check(beforeDisconnect.watch(localDirty), "断连前监听");
        client.disconnect();
        check(client.accountTag() == null && !beforeDisconnect.valid() && localDirty.markClean(),
                "断连时撤销选择并置脏");
        link.session.receive(EMPTY.with("op", "hello"));
        link.pump();
        check(client.accountTag() != beforeTag && client.accountTag().equals(beforeTag)
                && client.packSelection().identity() != beforeDisconnect.identity(), "同账号重连不能复活旧授权");
        var beforeClose = client.packSelection();
        client.close();
        check(!beforeClose.valid() && client.accountTag() == null, "关闭客户端使选包失效");
        link.session.close();

        // 两个账号可以选中相同包且版本相同，发送换号消息失败时仍须重试。
        UUID other = UUID.randomUUID(), x = UUID.randomUUID(), y = UUID.randomUUID();
        server.putAccount(x, account(other, x).with(CONTROL_PACK_KEY, "custom.final"));
        server.putAccount(y, account(other, y).with(CONTROL_PACK_KEY, "custom.final"));
        var sent = new ArrayDeque<DataObject>();
        var attempts = new AtomicInteger();
        try (var retry = new DatabaseSession(server, other, CODEC, packet -> {
            if (attempts.incrementAndGet() == 2) throw new IllegalStateException("模拟发送失败");
            sent.add(packet);
        })) {
            retry.tick();
            server.bindAccount(other, y);
            reject(IllegalStateException.class, retry::tick);
            retry.tick();
            check(sent.size() == 2 && sent.getLast().get("accountId", UUID.class).equals(y),
                    "未送出的绑定在下一次同步时重试");
        }
        server.close();
    }

    private static void duringFirstRead() {
        var server = new ServerDatabaseRegistryImpl();
        register(server);
        server.exposeCommon("role.armor");
        UUID player = UUID.randomUUID(), id = UUID.randomUUID();
        var link = new Link(server, player);
        reject(SecurityException.class, () -> result(link.client.read("role.armor", EMPTY)));
        server.forPlayer(player).putAccount(id, account(player, id));
        link.pump();
        Role source = role(server.forPlayer(player));
        source.armorResult = new CompletableFuture<>();
        var mark = new DirtyMarkTransfer();
        var read = link.client.read("role.armor", EMPTY, mark);
        link.pump();
        source.armorChanges.markDirty();
        link.pump();
        check(!mark.isDirty() && !read.toCompletableFuture().isDone(), "首次读取成功前暂存脏信号");
        source.armorResult.complete(EMPTY);
        link.pump();
        check(result(read).values().isEmpty() && mark.markClean(), "首次读取完成后补发期间发生的变化");
        link.client.close();
        link.session.close();
        server.close();
    }

    private static WeakReference<DirtyMarkTransfer> temporaryListener(Link link) {
        var temporary = new DirtyMarkTransfer();
        link.read(temporary);
        return new WeakReference<>(temporary);
    }

    /** 只在已确定发生弱引用回收时检查，允许 JVM 禁用显式 GC。 */
    private static void unsubscribe() {
        var server = new ServerDatabaseRegistryImpl();
        register(server);
        server.exposeCommon("role.health");
        UUID player = UUID.randomUUID(), id = UUID.randomUUID();
        server.putAccount(id, account(player, id));
        var link = new Link(server, player);
        var kept = new DirtyMarkTransfer();
        link.read(kept);
        var temporary = temporaryListener(link);
        var storage = server.forPlayer(player);
        Role source = role(storage);
        check(source.healthChanges.size() == 1, "同一查询的两个调用方共享服务端订阅");
        var witness = new WeakReference<>(new Object());
        System.gc();
        if (witness.refersTo(null)) check(temporary.refersTo(null), "请求桩不得强持有已释放的调用方标记");
        link.pump();
        source.changeHealth(30);
        link.pump();
        check(kept.markClean() && !storage.release("role"), "任一调用方仍持有标记时继续转发");
        Reference.reachabilityFence(kept);
        var last = new WeakReference<>(kept);
        kept = null;
        System.gc();
        if (last.refersTo(null) && temporary.refersTo(null)) {
            link.client.tick();
            check(link.toServer.size() == 1 && "cancel".equals(CODEC.decode(link.toServer.getFirst()).getString("op")),
                    "最后一个弱引用失效后撤销远端订阅");
            link.pump();
            check(storage.release("role"), "取消消息生效后服务端不再持有订阅");
        }
        link.client.close();
        link.session.close();
        server.close();
    }

    private static <T> T result(CompletionStage<T> stage) {
        return stage.toCompletableFuture().orTimeout(3, TimeUnit.SECONDS).join();
    }

    private static void rejectStale(CompletionStage<DataObject> stage) {
        try {
            result(stage);
        } catch (CancellationException | SecurityException expected) {
            return;
        } catch (CompletionException error) {
            if (error.getCause() instanceof SecurityException || error.getCause() instanceof CancellationException) return;
            throw error;
        }
        throw new AssertionError("绑定失效或断连后仍交付旧快照");
    }

    private static void reject(Class<? extends RuntimeException> expected, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException failure) {
            if (expected.isInstance(failure instanceof CompletionException ? failure.getCause() : failure)) return;
            throw failure;
        }
        throw new AssertionError("预期抛出 " + expected.getSimpleName());
    }

    private static void check(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }
}
