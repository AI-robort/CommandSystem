package org.blackhuhu.commandsystem.api;

import org.blackhuhu.commandsystem.subsystem.database.PackFixtures;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.database.data_base_server.ServerDatabaseRegistry;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.auto_register.control_pack.ControlPackImpl;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;
import org.blackhuhu.commandsystem.subsystem.database.DirtyListeners;
import org.blackhuhu.commandsystem.subsystem.database.client.ClientDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.server.DatabaseSession;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.infrastructure.ProducerStamp;

import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import static org.blackhuhu.commandsystem.subsystem.database.FileSystemModule.filesOf;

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
        database.registerDatabaseMethod("role", () -> Role.class);
        database.registerDataGetter("role:id", Role::identity);
        database.registerDataGetter("role:health", Role::health);
        database.registerAsyncDataGetter("role:armor", Role::armor);
        database.registerAsyncDataGetter("role:wait", Role::waitForUpdate);
        database.init(EMPTY);
    }

    private static Role role(DatabaseRegistry database) {
        return (Role) database.get("role", Module.class).orElseThrow();
    }

    private static DataObject account(UUID player, UUID id) {
        return EMPTY.with("playerId", player).with("accountId", id);
    }

    public static void main(String[] args) {
        dirtyTransitions();
        localReads();
        listenerCallbacks();
        accounts();
        cacheBindings();
        network();
        networkPaths();
        accountBindings();
        packBindings();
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
        reject(UnsupportedOperationException.class, () -> result(client.read("role:id", EMPTY, dirty)));
        check(CREATED.get() == before, "不支持监听时无需创建实例");
        int retired = result(client.read("role:id", EMPTY)).getInt("instance");
        check(client.release("role"), "无订阅且空闲的实例应可释放");
        var snapshot = result(client.read("role:health", EMPTY, dirty));
        Role role = role(client);
        check(snapshot.getInt("instance") == role.id && role.id != retired, "释放后的 get 与 read 应共用重建的实例");
        result(client.read("role:health", EMPTY, dirty));
        check(role.healthChanges.size() == 1, "重复登记同一标记应去重");
        role.changeHealth(90);
        role.changeHealth(75);
        check(!client.release("role"), "仍有本地订阅时不能释放实例");
        result(client.read("role:armor", EMPTY, dirty));
        check(dirty.isDirty() && dirty.isDirty() && dirty.markClean() && !dirty.markClean(),
                "连续置脏合并，读取与查询不置净");
        role.armorChanges.markDirty();
        check(dirty.markClean(), "标记已经脏时也应登记其他目标");
        check(result(client.read("role:health", EMPTY)).getInt("health") == 75, "普通读取取得最新快照");
        role.changeHealth(60);
        check(dirty.markClean(), "置净和普通读取不取消监听");
        var callbacks = new AtomicInteger();
        var later = new DirtyMarkTransfer(callbacks::incrementAndGet);
        role.armorResult = new CompletableFuture<>();
        var firstRead = client.read("role:armor", EMPTY, later);
        role.armorChanges.markDirty();
        role.armorChanges.markDirty();
        check(!later.isDirty() && callbacks.get() == 0, "首次异步读取成功前不向调用方转发变化");
        role.armorResult.complete(EMPTY);
        result(firstRead);
        check(later.markClean() && callbacks.get() == 1, "首次读取成功后合并补发期间的变化");
        var failedCallbacks = new AtomicInteger();
        var failed = new DirtyMarkTransfer(failedCallbacks::incrementAndGet);
        role.armorResult = new CompletableFuture<>();
        var failedRead = client.read("role:armor", EMPTY, failed);
        role.armorChanges.markDirty();
        role.armorResult.completeExceptionally(new IllegalStateException("读取失败"));
        reject(IllegalStateException.class, () -> result(failedRead));
        role.armorChanges.markDirty();
        check(!failed.isDirty() && failedCallbacks.get() == 0, "失败的首次读取不转发暂存及后续变化");
        check(later.markClean() && callbacks.get() == 2, "其他读取失败不影响先前成功的监听");
        client.disconnect();
        check(role(client) == role, "断开远端连接应保留客户端的本地存储");
        role.armorChanges.markDirty();
        check(later.markClean(), "客户端本地监听不依赖网络连接");
        client.close();
    }

    private static void dirtyTransitions() {
        var silent = new DirtyMarkTransfer(null);
        silent.markDirty();
        check(silent.markClean() && !silent.isDirty(), "空回调保留原有置脏和置净行为");

        var calls = new AtomicInteger();
        var owner = new AtomicReference<DirtyMarkTransfer>();
        var mark = new DirtyMarkTransfer(() -> {
            check(owner.get().isDirty(), "回调开始前必须完成置脏");
            calls.incrementAndGet();
        });
        owner.set(mark);
        check(!mark.isDirty() && calls.get() == 0, "构造时不通知");
        IntStream.range(0, 1024).parallel().forEach(i -> mark.markDirty());
        check(calls.get() == 1 && mark.isDirty(), "并发置脏只触发一次回调");
        check(mark.markClean() && !mark.markClean() && calls.get() == 1, "置净不通知");
        mark.markDirty();
        check(calls.get() == 2, "置净后的下一次变化立即触发新一轮回调");
    }

    private static void listenerCallbacks() {
        var listeners = new DirtyListeners();
        var added = new DirtyMarkTransfer();
        var failing = new DirtyMarkTransfer(() -> {
            listeners.add(added);
            throw new IllegalStateException("模拟监听回调失败");
        });
        var calls = new AtomicInteger();
        var other = new DirtyMarkTransfer(calls::incrementAndGet);
        listeners.add(failing);
        listeners.add(other);
        listeners.markDirty();
        check(failing.isDirty() && other.markClean() && calls.get() == 1, "回调失败不影响其他监听者");
        check(!added.isDirty(), "回调中新增的监听者不参与本轮通知");
        listeners.markDirty();
        check(added.isDirty() && other.isDirty() && calls.get() == 2, "下一轮同时通知新增和原有监听者");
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
        reject(SecurityException.class, () -> result(server.read("role:id", EMPTY)));
        reject(IllegalArgumentException.class, () -> server.putAccount(a, first.without("playerId")));
        reject(IllegalArgumentException.class, () -> server.putAccount(b, first));
        check(server.account(a).isEmpty() && server.accountByPlayer(player).isEmpty(), "写入失败应保留两个索引");
        server.putAccount(a, first);
        server.putAccount(b, account(player, b));
        check(server.account(a).orElseThrow() == server.accountByPlayer(player).orElseThrow()
                && server.account(a).orElseThrow().revision().equals(first.revision()),
                "新建第二个账号不切号，两个索引仍指向同一份资料");
        reject(UnsupportedOperationException.class, () -> server.account(a).orElseThrow()
                .get("playerId").orElseThrow().commitJava(other));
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
        check(bound.account() == server.accountByPlayer(player).orElseThrow()
                && bound.account().revision().equals(updated.revision())
                && role(bound) == original, "刷新资料和重复选中当前账号不会使绑定或存储失效");
        check(result(bound.read("role:id", EMPTY)).values().size() == 1, "读取函数的业务参数不含账号资料");
        var waiting = bound.read("role:wait", EMPTY);
        var oldMark = new DirtyMarkTransfer();
        result(bound.read("role:health", EMPTY, oldMark));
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

    /** 同一个固定版本的来源，每次实际加载返回不同编号，便于区分命中和重读。 */
    private static final class MemorySource implements Cache.Source<Integer> {
        final Stamp stamp = new ProducerStamp();
        final AtomicInteger loads = new AtomicInteger();
        final CompletableFuture<Void> started = new CompletableFuture<>();
        final CompletableFuture<Void> resume = new CompletableFuture<>();

        @Override public Stamp stamp() { return stamp; }

        @Override public CompletionStage<Integer> load(Stamp expected) {
            int id = loads.incrementAndGet();
            started.complete(null);
            return resume.thenApply(ignored -> id);
        }
    }

    private static MemorySource changeDuringLoad(Cache view, Runnable change) {
        var source = new MemorySource();
        var pending = view.read(source);
        result(source.started);
        check(!pending.toCompletableFuture().isDone(), "切换前缓存请求仍在加载");
        change.run();
        source.resume.complete(null);
        reject(IllegalStateException.class, () -> result(pending));
        reject(IllegalStateException.class, () -> result(view.read(source)));
        check(source.loads.get() == 1, "旧缓存视图不能再次加载来源");
        return source;
    }

    private static void cacheBindings() {
        try (var server = new ServerDatabaseRegistryImpl()) {
            register(server);
            UUID player = UUID.randomUUID(), a = UUID.randomUUID(), b = UUID.randomUUID();
            reject(SecurityException.class, server::cache);
            reject(SecurityException.class, () -> server.forPlayer(player).cache());
            var link = new Link(server, player);
            try (var client = link.client; var session = link.session) {
                changeDuringLoad(client.cache(), () -> {
                    server.putAccount(a, account(player, a));
                    link.pump();
                });
                server.putAccount(b, account(player, b));
                var first = server.forPlayer(player);
                var view = first.cache();
                var shared = new MemorySource();
                shared.resume.complete(null);
                check(result(view.read(shared)) == 1
                        && result(server.storageByAccount(a).orElseThrow().cache().read(shared)) == 1,
                        "同账号的不同入口共享内存命中");
                var late = changeDuringLoad(view, () -> {
                    changeDuringLoad(client.cache(), () -> {
                        server.bindAccount(player, b);
                        link.pump();
                    });
                    reject(SecurityException.class, first::cache);
                    reject(IllegalStateException.class, () -> result(view.read(shared)));
                    check(result(server.forPlayer(player).cache().read(shared)) == 2, "切号后隔离两个账号的缓存");
                    server.bindAccount(player, a);
                    link.pump();
                });
                var restored = server.forPlayer(player).cache();
                check(result(restored.read(shared)) == 1 && shared.loads.get() == 2, "切回账号应复用原有内存结果");
                check(result(restored.read(late)) == 2, "切回同一账号也不能发布旧绑定的在途结果");
                var interrupted = changeDuringLoad(client.cache(), client::disconnect);
                check(result(client.cache().read(interrupted)) == 2, "断连后客户端使用独立的本地缓存");
            }
        }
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
            client.registerProxy("role:health", true);
            client.registerProxy("role:<id>/health", true);
            client.registerProxy("role:armor", true);
            client.registerProxy("role:wait", false);
            client.registerProxy("role:id", false);
            client.registerFileSource(ControlPack.KEY, () -> ControlPackImpl.class);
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
            var future = client.read("role:health", EMPTY, dirty);
            pump();
            return result(future);
        }
    }

    private static void network() {
        var server = new ServerDatabaseRegistryImpl();
        register(server);
        server.exposeCommon("role:health");
        server.exposeCommon("role:wait");
        UUID player = UUID.randomUUID(), a = UUID.randomUUID(), b = UUID.randomUUID();
        server.putAccount(a, account(player, a));
        server.putAccount(b, account(player, b));
        var link = new Link(server, player);
        int before = CREATED.get();
        var forbidden = link.client.read("role:id", EMPTY);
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
        var pending = link.client.read("role:wait", EMPTY);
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
        var interrupted = link.client.read("role:wait", EMPTY);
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

    private static void networkPaths() {
        try (var server = new ServerDatabaseRegistryImpl()) {
            server.registerDatabaseMethod("role", () -> Role.class);
            for (String invalid : new String[]{"/x", "x/", "x//y", "./x", "x/../y", "x\\y", "<>/x",
                    "<a.b>/x", "<id>/<id>", "**/x/**/y", "x/**"}) {
                reject(IllegalArgumentException.class, () -> server.registerDataGetter("role:" + invalid, Role::identity));
            }
            server.registerDataGetter("role:<id>/health", Role::health);
            reject(IllegalArgumentException.class, () -> server.registerDataGetter("role:<name>/health", Role::identity));
            server.registerDataGetter("role:admin/health", Role::identity);
            server.exposeCommon("role:<id>/health");
            server.init(EMPTY);
            UUID player = UUID.randomUUID(), id = UUID.randomUUID();
            server.putAccount(id, account(player, id));
            var link = new Link(server, player);
            try (var client = link.client; var session = link.session) {
                int before = CREATED.get();
                var forbidden = client.read("role:admin/health", EMPTY);
                link.pump();
                reject(SecurityException.class, () -> result(forbidden));
                check(CREATED.get() == before, "私有固定路径优先，不能回退到公开模板或加载存储");

                var args = EMPTY.with("detail", true);
                var a = new DirtyMarkTransfer();
                var b = new DirtyMarkTransfer();
                var first = client.read("role:01/health", args, a);
                var packet = CODEC.decode(link.toServer.getFirst());
                check(packet.getString("key").equals("role:01/health")
                        && java.util.Arrays.equals(CODEC.encode(packet.getObject("args")), CODEC.encode(args)), "代理只传具体路径和原始参数");
                var second = client.read("role:02/health", args, b);
                var repeated = client.read("role:01/health", args, a);
                link.pump();
                check(result(first).getString("id").equals("01") && result(second).getString("id").equals("02")
                        && result(repeated).getBoolean("detail"), "服务端按具体路径注入参数");
                var source = role(server.forPlayer(player));
                check(source.healthChanges.size() == 2, "相同模板下的不同路径独立订阅，重复读取共享订阅");
                source.changeHealth(75);
                session.tick();
                check(link.toClient.size() == 2, "两个已公开的具体路径各自通知变更");
                link.pump();
                check(a.markClean() && b.markClean(), "两条路径的监听均收到通知");
            }
        }
    }

    private static void accountBindings() {
        var server = new ServerDatabaseRegistryImpl();
        register(server);
        UUID player = UUID.randomUUID(), a = UUID.randomUUID();
        var link = new Link(server, player);
        var client = link.client;
        check(server.accountTag(player) == null && client.accountTag() == null, "无账号时不发布有效标签");
        server.putAccount(a, account(player, a));
        link.pump();
        var tag = client.accountTag();
        check(tag != null && tag.equals(server.accountTag(player)), "首个绑定应与服务端一致");
        client.disconnect();
        check(client.accountTag() == null, "断连时撤销绑定");
        client.connect(DatabasePaths.clientCache().resolve("reconnect"));
        link.session.receive(EMPTY.with("op", "hello"));
        link.pump();
        check(client.accountTag() != tag && client.accountTag().equals(tag), "同账号重连不能复活旧授权");
        client.close();
        check(client.accountTag() == null, "关闭客户端使绑定失效");
        link.session.close();

        UUID other = UUID.randomUUID(), x = UUID.randomUUID(), y = UUID.randomUUID();
        server.putAccount(x, account(other, x));
        server.putAccount(y, account(other, y));
        var sent = new ArrayDeque<DataObject>();
        var attempts = new AtomicInteger();
        try (var retry = new DatabaseSession(server, other, CODEC, packet -> {
            if (attempts.incrementAndGet() == 2) throw new IllegalStateException("模拟发送失败");
            sent.add(packet);
        })) {
            retry.tick();
            server.bindAccount(other, y);
            reject(IllegalStateException.class, retry::tick);
            check(retry.announcedTag() == null, "换号通知发送失败时撤销旧绑定");
            retry.tick();
            check(retry.announcedTag().equals(server.accountTag(other))
                    && sent.size() == 2 && sent.getLast().get("accountId", UUID.class).equals(y),
                    "未送出的绑定在下一次同步时重试");
        }
        server.close();
    }

    private static Optional<String> pack(DatabaseRegistry database) {
        return filesOf(database).get(ControlPack.KEY, ControlPack.class).orElseThrow().currentKey();
    }

    /** 账号标签和控制包代次相互独立。模拟合并更新和同一连接内迟到的旧消息。 */
    private static void packBindings() {
        try (var packs = new PackFixtures("A", "B", "C", "D"); var server = new ServerDatabaseRegistryImpl()) {
            packs.install(server);
            server.registerFileSource(ControlPack.KEY, () -> ControlPackImpl.class);
            register(server);
            server.exposeCommon("role:health");
            server.exposeCommon("role:wait");
            UUID player = UUID.randomUUID(), first = UUID.randomUUID(), second = UUID.randomUUID();
            var a = account(player, first).with("private", "server-only").with(ControlPack.ACCOUNT_FIELD, "custom:A");
            var b = a.with(ControlPack.ACCOUNT_FIELD, "custom:B");
            var c = a.with(ControlPack.ACCOUNT_FIELD, "custom:C");
            reject(SecurityException.class, () -> server.selectControlPack("custom:A"));
            reject(SecurityException.class, () -> server.forPlayer(player).selectControlPack("custom:A"));
            var link = new Link(server, player);
            server.putAccount(first, a);
            server.putAccount(second, account(player, second).with(ControlPack.ACCOUNT_FIELD, "custom:D"));
            var readOnly = (ServerDatabaseRegistry) server.storageByPlayer(player).orElseThrow();
            reject(SecurityException.class, () -> readOnly.selectControlPack(null));
            link.pump();
            try (var client = link.client; var session = link.session) {
                var active = server.forPlayer(player);
                check(pack(active).orElseThrow().equals("custom:A") && pack(client).orElseThrow().equals("custom:A"),
                        "首次建立存储和首次绑定客户端应取当前账号的包");
                var clientTag = client.accountTag();
                var serverTag = session.announcedTag();
                var root = client.fileRoot(ControlPack.KEY);
                var before = root.stamp();
                var cache = client.cache();
                var dirty = new DirtyMarkTransfer();
                link.read(dirty);
                var waiting = client.read("role:wait", EMPTY);
                link.pump();

                server.putAccount(first, a.with("private", "modified"));
                var original = active.account();
                var serverRoot = active.fileRoot(ControlPack.KEY);
                var serverBefore = serverRoot.stamp();
                for (String invalid : new String[]{"", "  ", "..", "../other", "A/B", "A\\B", "zip:pack"}) {
                    reject(IllegalArgumentException.class, () -> active.selectControlPack(invalid));
                }
                active.selectControlPack("custom:A");
                check(active.account() == original && serverBefore.same(serverRoot.stamp()),
                        "非法选择和重复选择不改变账号快照或文件根");
                session.tick();
                check(link.toClient.isEmpty() && before.same(root.stamp()), "无关的资料更新不重复同步包");
                String missing = "custom:not-installed-" + UUID.randomUUID();
                reject(SecurityException.class, () -> active.selectControlPack(missing));
                check(active.account() == original && serverBefore.same(serverRoot.stamp()), "缺包不能影响当前绑定");
                active.selectControlPack("custom:B");
                var changed = active.account();
                check(changed == server.account(first).orElseThrow()
                        && changed == server.accountByPlayer(player).orElseThrow()
                        && changed.getString("private").equals("modified")
                        && changed.getString(ControlPack.ACCOUNT_FIELD).equals("custom:B")
                        && pack(active).orElseThrow().equals("custom:B"), "合法选择原子更新账号索引并保留其他字段");
                active.selectControlPack("custom:A");
                link.pump();
                check(pack(client).orElseThrow().equals("custom:A") && !before.same(root.stamp()),
                        "同一轮内切走再切回也必须撤销旧授权");

                active.selectControlPack("custom:B");
                session.tick();
                var late = CODEC.decode(link.toClient.remove());
                check(late.values().keySet().equals(Set.of("op", "accountId", "epoch", "packVersion",
                        ControlPack.ACCOUNT_FIELD, "packs")), "绑定通知不得附带账号其他资料");
                server.putAccount(first, c);
                link.pump();
                var current = root.stamp();
                client.receive(late);
                check(current.same(root.stamp()) && pack(active).orElseThrow().equals("custom:C")
                        && pack(client).orElseThrow().equals("custom:C"), "同账号较旧的包通知不能覆盖当前选择");
                check(client.accountTag() == clientTag && session.announcedTag() == serverTag && client.cache() == cache
                        && !waiting.toCompletableFuture().isDone(), "换包保留账号授权、缓存和未完成的业务请求");
                role(active).pending.complete(EMPTY.with("ok", true));
                role(active).changeHealth(85);
                link.pump();
                check(result(waiting).getBoolean("ok") && dirty.markClean(), "换包后原来的请求和订阅仍生效");

                reject(SecurityException.class, () -> active.selectControlPack(missing));
                link.pump();
                check(pack(client).orElseThrow().equals("custom:C"), "拒绝未安装的包后保留旧包");
                active.selectControlPack(null);
                link.pump();
                check(active.account().get(ControlPack.ACCOUNT_FIELD).isEmpty() && pack(client).isEmpty()
                        && pack(active).isEmpty() && !root.available(), "后端清除选择时删除字段并解除两端的选包");
                reject(IllegalArgumentException.class, () -> server.putAccount(first, a.with(ControlPack.ACCOUNT_FIELD, "../other")));
                session.tick();
                check(link.toClient.isEmpty() && pack(active).isEmpty(), "非法包键既不生效也不向客户端下发");
                server.bindAccount(player, second);
                reject(SecurityException.class, () -> active.selectControlPack("custom:A"));
                link.pump();
                client.receive(late);
                server.putAccount(first, b);
                link.pump();
                check(pack(client).orElseThrow().equals("custom:D"), "旧账号更新和旧绑定通知都不能改变当前包");
                server.bindAccount(player, first);
                reject(SecurityException.class, () -> active.selectControlPack("custom:A"));
                link.pump();
                check(pack(server.forPlayer(player)).orElseThrow().equals("custom:B") && pack(client).orElseThrow().equals("custom:B"),
                        "切回已有存储时应用该账号最新的包");
                client.disconnect();
                client.receive(late);
                check(client.accountTag() == null && pack(client).isEmpty(), "断连后迟到的通知不能恢复选包");
            }
        }
    }

    private static void duringFirstRead() {
        var server = new ServerDatabaseRegistryImpl();
        register(server);
        server.exposeCommon("role:armor");
        UUID player = UUID.randomUUID(), id = UUID.randomUUID();
        var link = new Link(server, player);
        reject(SecurityException.class, () -> result(link.client.read("role:armor", EMPTY)));
        server.forPlayer(player).putAccount(id, account(player, id));
        link.pump();
        Role source = role(server.forPlayer(player));
        source.armorResult = new CompletableFuture<>();
        var callbacks = new AtomicInteger();
        var mark = new DirtyMarkTransfer(callbacks::incrementAndGet);
        var read = link.client.read("role:armor", EMPTY, mark);
        link.pump();
        source.armorChanges.markDirty();
        link.pump();
        check(!mark.isDirty() && callbacks.get() == 0 && !read.toCompletableFuture().isDone(), "首次读取成功前暂存脏信号");
        source.armorResult.complete(EMPTY);
        check(callbacks.get() == 0, "服务端完成读取时不能直接触发客户端回调");
        link.pump();
        check(result(read).values().isEmpty() && mark.markClean() && callbacks.get() == 1, "客户端接收补发信号后回调一次");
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
        server.exposeCommon("role:health");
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
