package org.blackhuhu.commandsystem.subsystem.database.cache;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache.Key;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType.Definition;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.client.ClientDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** 双端使用独立配置根、编解码器和真实数据库。仅用队列替代游戏连接，消息仍经过二进制往返。 */
public final class CachePeerCheck {
    private static final String FILE = "public.txt";
    private static final String ID = "same";
    private static final Definition DOWNLOAD = new Definition("test.download", 2);
    private static final Definition UPLOAD = new Definition("test.upload", 3);
    private static final Key LOCAL = new Key(DOWNLOAD.type(), ID);
    private static final UUID ALPHA = UUID.randomUUID();
    private static final UUID BETA = UUID.randomUUID();

    private static Key uploaded(UUID player) { return new Key(UPLOAD.type(), player + "/" + ID); }

    private static final class Endpoint implements AutoCloseable {
        final DataObjectCodec codec = DataObjectTypeRegister.builtins().create();
        final DatabaseRegistryImpl database;
        final ResourceCacheRuntime runtime;
        int bakes;

        Endpoint(Path root, Side side) throws Exception {
            boolean server = side == Side.SERVER;
            database = server ? new ServerDatabaseRegistryImpl() : new ClientDatabaseRegistryImpl(codec, packet -> {
                throw new AssertionError("公开缓存查询不能走账号读取通道");
            });
            var registry = new ResourceCacheRegistryImpl(side, root, codec);
            var other = server ? Side.CLIENT : Side.SERVER;
            registry.senderPort(other, "test", "1", true).registerSender(Pattern.compile(Pattern.quote(FILE)),
                    new ResourceCacheType() {
                        @Override public Definition definition() { return server ? DOWNLOAD : UPLOAD; }
                        @Override public Entry submit(String path, SourceFiles sources) {
                            return new Entry(ID, path, Set.of(), Set.of());
                        }
                        @Override public void bake(Entry entry, Inputs inputs, OutputStream output) throws IOException {
                            bakes++;
                            try (var stream = inputs.openFile(entry.entryFile())) { stream.transferTo(output); }
                        }
                    });
            registry.receiverPort(other, "test", "1").registerReceiver(server ? UPLOAD : DOWNLOAD, String.class,
                    (key, stream) -> new ResourceCacheType.Loaded<>(
                            new String(stream.readAllBytes(), StandardCharsets.UTF_8),
                            codec.builder().put("id", key.id()).build()));
            runtime = new ResourceCacheRuntime(root, registry, codec);
            database.attachResourceCache(runtime);
            database.registerDatabaseMethod(ResourceCache.KEY, new ModuleHandle<>(ResourceCacheImpl.class));
            database.init(codec.builder().build());
            runtime.start();
            drain();
            runtime.tick();
        }

        ResourceCache account(UUID player) {
            var server = (ServerDatabaseRegistryImpl) database;
            var account = UUID.randomUUID();
            server.putAccount(account, codec.builder().put("playerId", player).put("accountId", account).build());
            return cache(server.forPlayer(player));
        }

        // 等待此前提交的扫描、装载和落盘结束，下一次 tick 再执行主线程发布。
        void drain() throws Exception { runtime.submit(() -> null).get(10, TimeUnit.SECONDS); }

        @Override public void close() { database.close(); }
    }

    private static ResourceCache cache(DatabaseRegistry database) {
        return database.get(ResourceCache.KEY, ResourceCache.class).orElseThrow();
    }

    private static final class Link implements AutoCloseable {
        final Endpoint server;
        final Endpoint client;
        final CachePeer serverPeer;
        final CachePeer clientPeer;
        final ArrayDeque<DataObject> incoming = new ArrayDeque<>();
        final ArrayDeque<DataObject> outgoing = new ArrayDeque<>();
        int downloads, uploads, requests, offers;
        boolean corrupt;
        DataObject lastBody;

        Link(Endpoint server, Endpoint client, UUID player) {
            this.server = server;
            this.client = client;
            serverPeer = server.runtime.connect(player, packet -> incoming.add(client.codec.decode(server.codec.encode(packet))));
            clientPeer = client.runtime.connect(null, packet -> outgoing.add(server.codec.decode(client.codec.encode(packet))));
        }

        void exchange() throws Exception {
            for (int i = 0; i < 12; i++) {
                server.runtime.tick();
                client.runtime.tick();
                serverPeer.tick();
                clientPeer.tick();
                while (!incoming.isEmpty()) deliver(incoming.remove(), true);
                while (!outgoing.isEmpty()) deliver(outgoing.remove(), false);
                server.drain();
                client.drain();
            }
        }

        private void deliver(DataObject packet, boolean download) {
            switch (packet.getString("op")) {
                case "cache.offer" -> offers++;
                case "cache.request" -> requests++;
                case "cache.content" -> {
                    if (download) {
                        downloads++;
                        lastBody = packet;
                        if (corrupt) {
                            // 长度和序列号保持一致，单独验证摘要不匹配的拒绝路径。
                            byte[] bytes = packet.get("bytes", byte[].class);
                            bytes[0] ^= 1;
                            packet = packet.with("bytes", bytes);
                        }
                    } else uploads++;
                }
            }
            if (download) clientPeer.receive(packet);
            else serverPeer.receive(packet);
        }

        @Override public void close() {
            serverPeer.close();
            clientPeer.close();
        }
    }

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("cache-peer-check-");
        try {
            Path server = source(root, "server", "from server");
            Path alpha = source(root, "alpha", "from A");
            Path beta = source(root, "beta", "from B");
            first(server, alpha, beta);
            restart(server, alpha);
            releaseSlots(Files.createDirectory(root.resolve("bad-length")), false);
            releaseSlots(Files.createDirectory(root.resolve("timeout")), true);
            System.out.println("CachePeerCheck passed");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static Path source(Path root, String name, String content) throws IOException {
        Path path = Files.createDirectory(root.resolve(name));
        Files.writeString(path.resolve(FILE), content);
        return path;
    }

    private static void first(Path serverRoot, Path aRoot, Path bRoot) throws Exception {
        try (var server = new Endpoint(serverRoot, Side.SERVER);
             var a = new Endpoint(aRoot, Side.CLIENT);
             var b = new Endpoint(bRoot, Side.CLIENT);
             var alpha = new Link(server, a, ALPHA);
             var beta = new Link(server, b, BETA)) {
            var viewA = server.account(ALPHA);
            var viewB = server.account(BETA);
            var local = cache(a.database);
            var first = new DirtyMarkTransfer();
            var second = new DirtyMarkTransfer();
            var forbidden = new DirtyMarkTransfer();
            check(viewA.current(uploaded(ALPHA), String.class, first).isEmpty()
                    && local.current(LOCAL, String.class, second).isEmpty(), "未握手不能读取成品");
            check(viewA.current(uploaded(BETA), String.class, forbidden).isEmpty(), "不能监听他人上传");
            alpha.exchange();
            beta.exchange();
            check(first.markClean() && second.markClean() && !forbidden.isDirty(), "首次发布只通知授权订阅者");
            check(alpha.downloads == 1 && alpha.uploads == 1 && beta.downloads == 1 && beta.uploads == 1,
                    "双向首次握手各发一次正文");
            assertValue(viewA, uploaded(ALPHA), "from A");
            assertValue(viewB, uploaded(BETA), "from B");
            assertValue(local, LOCAL, "from server");
            check(viewB.current(uploaded(ALPHA), String.class, null).isEmpty()
                    && viewA.current(uploaded(BETA), String.class, null).isEmpty()
                    && viewA.current(new Key(UPLOAD.type(), ID), String.class, null).isEmpty(), "上传必须由连接 UUID 隔离");
            alpha.close();
            alpha.clientPeer.receive(alpha.lastBody);
            alpha.exchange();
            check(first.markClean() && second.markClean() && viewA.current(uploaded(ALPHA), String.class, null).isEmpty()
                    && local.current(LOCAL, String.class, null).isEmpty(), "断开撤销双向授权，迟到正文不能复活");
            assertValue(viewB, uploaded(BETA), "from B");
            try (var reconnect = new Link(server, b, BETA)) {
                check(viewB.current(uploaded(BETA), String.class, null).isEmpty()
                        && cache(b.database).current(LOCAL, String.class, null).isEmpty(), "重连握手前旧连接授权仍然有效");
                reconnect.exchange();
                beta.close();
                assertValue(viewB, uploaded(BETA), "from B");
                assertValue(cache(b.database), LOCAL, "from server");
            }
        }
    }

    private static void restart(Path serverRoot, Path clientRoot) throws Exception {
        try (var server = new Endpoint(serverRoot, Side.SERVER);
             var client = new Endpoint(clientRoot, Side.CLIENT)) {
            var remote = server.account(ALPHA);
            var local = cache(client.database);
            check(local.current(LOCAL, String.class, null).isEmpty()
                    && remote.current(uploaded(ALPHA), String.class, null).isEmpty(), "磁盘存在不等同于获准读取");
            try (var link = new Link(server, client, ALPHA)) {
                link.exchange();
                assertValue(remote, uploaded(ALPHA), "from A");
                assertValue(local, LOCAL, "from server");
                check(link.offers == 2 && link.requests == 0 && link.downloads == 0 && link.uploads == 0
                        && client.bakes == 0 && server.bakes == 0, "重启命中时仅协商版本，不重新传输或烘焙");
                var mark = new DirtyMarkTransfer();
                var prior = local.current(LOCAL, String.class, mark).orElseThrow();
                link.corrupt = true;
                Files.writeString(serverRoot.resolve(FILE), "updated");
                server.runtime.refresh();
                link.exchange();
                check(link.downloads == 1 && !mark.isDirty()
                        && local.get(LOCAL, prior.artifact(), String.class).orElseThrow().equals("from server"),
                        "错误摘要不能替换有效成品");
            }
            try (var link = new Link(server, client, ALPHA)) {
                link.exchange();
                check(link.downloads == 1 && link.uploads == 0, "重连只补发上次校验失败的方向");
                assertValue(local, LOCAL, "updated");
                Files.delete(clientRoot.resolve(FILE));
                client.runtime.refresh();
                link.exchange();
                check(remote.current(uploaded(ALPHA), String.class, null).isEmpty(), "源文件移除后撤回对端成品");
            }
        }
    }

    /** 四个在途请求耗尽接收名额。错误回复或无回复不能使同一连接的后续资源永久饥饿。 */
    private static void releaseSlots(Path root, boolean timeout) throws Exception {
        var requests = new ArrayList<DataObject>();
        try (var client = new Endpoint(root, Side.CLIENT);
             var peer = client.runtime.connect(null, packet -> {
                 if (packet.getString("op").equals("cache.request")) requests.add(packet);
             })) {
            var view = cache(client.database);
            byte[] body = "ready".getBytes(StandardCharsets.UTF_8);
            for (int i = 1; i <= 5; i++) peer.receive(offer(client, i, i, body));
            advance(client, peer, 2);
            check(requests.size() == 4, "应先请求前四项并暂停第五项");
            for (int i = 0; i < 4; i++) {
                var request = requests.get(i);
                check(request.getLong("serial") == i + 1, "前四项应各请求一次");
                if (!timeout) peer.receive(content(request, new byte[1]));
            }
            if (timeout) {
                advance(client, peer, 599);
                check(requests.size() == 4, "未满 600 tick 不能提前取消仍在等待的请求");
                advance(client, peer, 1);
            }
            // 包含异步查盘与后一拍收取结果。
            advance(client, peer, 2);
            check(requests.size() == 5 && requests.get(4).getLong("serial") == 5,
                    timeout ? "600 tick 后须放行第五项" : "四个错误长度的回复不能卡住第五项");
            for (int i = 0; i < 5; i++) peer.receive(content(requests.get(i), body));
            advance(client, peer, 2);
            assertValue(view, new Key(DOWNLOAD.type(), "slot5"), "ready");
            byte[] retry = "fixed".getBytes(StandardCharsets.UTF_8);
            for (int i = 1; i <= 4; i++) {
                check(view.current(new Key(DOWNLOAD.type(), "slot" + i), String.class, null).isEmpty(),
                        "已终止请求的迟到正文不能发布");
                peer.receive(offer(client, i, i + 5, retry));
            }
            advance(client, peer, 2);
            check(requests.size() == 9, "新版本应能再次使用全部四个名额");
            for (int i = 5; i < 9; i++) {
                check(requests.get(i).getLong("serial") == i + 1, "只能重试新声明");
                peer.receive(content(requests.get(i), retry));
            }
            advance(client, peer, 2);
            for (int i = 1; i <= 4; i++) assertValue(view, new Key(DOWNLOAD.type(), "slot" + i), "fixed");
        }
    }

    private static DataObject offer(Endpoint client, int id, long serial, byte[] bytes) {
        var artifact = ResourceCacheRuntime.artifact(DOWNLOAD, bytes);
        return client.codec.builder().put("op", "cache.offer").put("id", "slot" + id).put("serial", serial)
                .put("type", DOWNLOAD.type()).put("version", DOWNLOAD.formatVersion()).put("hash", artifact.sha256())
                .put("size", artifact.sizeBytes()).build();
    }

    private static DataObject content(DataObject request, byte[] bytes) {
        return request.with("op", "cache.content").with("bytes", bytes);
    }

    private static void advance(Endpoint endpoint, CachePeer peer, int ticks) throws Exception {
        for (int i = 0; i < ticks; i++) {
            endpoint.runtime.tick();
            peer.tick();
            endpoint.drain();
        }
    }

    private static void assertValue(ResourceCache cache, Key key, String expected) {
        var item = cache.current(key, String.class, null).orElseThrow();
        check(item.value().equals(expected) && item.fields().getString("id").equals(key.id())
                && cache.get(key, item.artifact(), String.class).orElseThrow().equals(expected), "成品和字段须同时发布 " + key);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
