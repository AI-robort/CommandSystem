package org.blackhuhu.commandsystem.subsystem.database.file_source;

import com.google.common.hash.Hashing;
import com.google.gson.*;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build.Registration;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.selection.ServerControlPackCatalog.Eligibility;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.transfer.ControlPackTransfer.Version;
import org.blackhuhu.commandsystem.api.sub_system.file_web.WebNodeFactory.ImportReader;
import org.blackhuhu.commandsystem.subsystem.backend.build_config.BuildTable;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;
import org.blackhuhu.commandsystem.util.file_web.FileKey;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static org.blackhuhu.commandsystem.api.database.command_system.build_config.Build.*;
import static org.blackhuhu.commandsystem.util.Side.*;

/** 只用扫描元数据和静态导入语法。独立服务端不装配客户端工厂。 */
public final class PackSchema {
    private static final String PREFIX = ControlPack.KEY + ":";
    private final List<Registration> registrations;
    private final Map<String,ImportReader> readers;
    private final Map<Side,Map<String,Registration>> keys = new EnumMap<>(Side.class);

    public PackSchema(List<Registration> registrations, Map<String,ImportReader> readers) {
        this.registrations = List.copyOf(registrations);
        this.readers = Map.copyOf(readers);
        keys.put(CLIENT, new HashMap<>());
        keys.put(SERVER, new HashMap<>());
        for (var rule : registrations) {
            if (rule.side() == COMMON || keys.get(rule.side()).putIfAbsent(rule.key(), rule) != null)
                throw new IllegalArgumentException("构建元数据重复或未分端 " + rule);
        }
    }

    public List<Registration> registrations() { return registrations; }
    @FunctionalInterface interface Source { byte[] read(String path) throws IOException; }
    private record Edge(Side side, String path, boolean imports) {}
    record Graph(Map<String,Version> files, Set<String> server, UUID revision) {}

    /** 一个包根的声明。索引只检查入口名称，交付前才核对实际依赖。 */
    final class Layout {
        final BuildDocument document;
        final DataObject common, client, server;
        final BuildTable serverTable;
        final DataObjectCodec codec;
        final List<Edge> roots = new ArrayList<>();
        final Map<Side,Set<String>> declared = new EnumMap<>(Side.class);
        final Source source;
        final Eligibility eligibility;
        private volatile Graph graph;
        private final java.util.concurrent.atomic.AtomicLong changes = new java.util.concurrent.atomic.AtomicLong();
        private volatile long confirmed = -1;
        private final Set<String> replaced = java.util.concurrent.ConcurrentHashMap.newKeySet();
        private boolean newPublicConfig;

        Layout(BuildDocument build, Source source, java.util.function.Predicate<String> files) {
            document = build;
            var doc = build.snapshot();
            codec = DataObjectContents.codecOf(doc).orElseThrow();
            this.source = source;
            if (doc.values().containsKey("modules")) throw new IllegalArgumentException("请将 modules 改为分端入口");
            for (var side : Side.values()) declared.put(side, new HashSet<>());
            common = section(doc, COMMON_BUILD, COMMON);
            client = section(doc, CLIENT_BUILD, CLIENT);
            server = section(doc, SERVER_BUILD, SERVER);
            var clientTable = BuildTable.clientPack(common, client);
            serverTable = BuildTable.of(Scope.CONTROL_PACK, SERVER,
                    codec.builder().put(COMMON_BUILD, common).put(SERVER_BUILD, server).build());
            var missingClient = new HashSet<String>();
            var missingServer = new HashSet<String>();
            boolean hasClient = check(clientTable, files, missingClient);
            boolean hasServer = check(serverTable, files, missingServer);
            boolean ai = hasServer && missingServer.isEmpty();
            eligibility = new Eligibility(hasClient, hasServer, Set.copyOf(missingClient), Set.copyOf(missingServer),
                    ai && hasClient && missingClient.isEmpty(), ai);
        }

        private DataObject section(DataObject doc, String name, Side side) {
            var visible = new LinkedHashMap<String,DataValue>();
            if (doc.values().containsKey(name)) {
                doc.getObject(name).values().forEach((key, raw) -> {
                    boolean c = keys.get(CLIENT).containsKey(key);
                    boolean s = keys.get(SERVER).containsKey(key);
                    if (!c && !s) {
                        // 未知服务端声明无法核验其私有依赖，不能把包作为可分发内容。
                        if (side == SERVER) throw new IllegalArgumentException("未知服务端构建键 " + key);
                        return;
                    }
                    if (side != SERVER && !c || side != CLIENT && !s)
                        throw new IllegalArgumentException("构建入口端不匹配 " + name + "/" + key);
                    visible.put(key,raw);
                });
            }
            return DataObjectContents.readOnly(codec.fromMap(visible));
        }

        private boolean check(BuildTable table, java.util.function.Predicate<String> files, Set<String> missing) {
            var side = table.side();
            boolean found = false;
            for (var rule : keys.get(side).values()) {
                if (rule.required()) missing.add(rule.key());
                var group = table.groups().get(rule.key());
                if (group == null) continue;
                var raw = common.values().get(rule.key());
                var shared = raw == null ? Set.of() : codec.registry().toJava(raw, DataObject.class).values().keySet();
                for (var item : group.values().entrySet()) {
                    var path = codec.registry().toJava(item.getValue(), DataObject.class)
                            .getString("path").substring(PREFIX.length());
                    if (!rule.suffix().isEmpty() && !path.toLowerCase(Locale.ROOT).endsWith("." + rule.suffix().toLowerCase(Locale.ROOT)))
                        throw new IllegalArgumentException("构建入口后缀无效 " + rule.key());
                    var origin = shared.contains(item.getKey()) ? COMMON : side;
                    declared.get(origin).add(path);
                    if (origin != COMMON || side == CLIENT)
                        roots.add(new Edge(origin, path, rule.imports() &&
                                (origin != COMMON || keys.get(SERVER).get(rule.key()).imports())));
                    if (!files.test(path)) continue;
                    found = true;
                    if (rule.requiredEntry().equals(item.getKey())) missing.remove(rule.key());
                }
            }
            return found;
        }

        Graph graph() throws IOException {
            var current = graph;
            return current != null && confirmed == changes.get() ? current : refresh();
        }

        void invalidate() { changes.incrementAndGet(); }
        void replaced(String path) { replaced.add(path); invalidate(); }
        Graph published() { return graph; }

        void prepareAfter(Layout previous) throws IOException {
            var last = previous.published();
            if (last == null) return;
            graph = last;
            newPublicConfig = !DataObjectContents.same(common, previous.common)
                    || !DataObjectContents.same(client, previous.client);
            refresh();
        }

        /** 所有端的依赖闭包都通过校验后才发布。公共文件只能通过显式公共入口共享。 */
        synchronized Graph refresh() throws IOException {
            long started = changes.get();
            if (graph != null && confirmed == started) return graph;
            var newIdentities = Set.copyOf(replaced);
            var queue = new ArrayDeque<>(roots);
            var visited = new HashSet<Edge>();
            var reached = new EnumMap<Side,Set<String>>(Side.class);
            for (Side s : Side.values()) reached.put(s, new TreeSet<>());
            var versions = new TreeMap<String,Version>();
            var aliases = new TreeMap<String,String>(String.CASE_INSENSITIVE_ORDER);
            long total = 0;
            while (!queue.isEmpty()) {
                var edge = queue.removeFirst();
                if (!visited.add(edge)) continue;
                String path = edge.path;
                PackIndex.validateEntry(path);
                var before = aliases.putIfAbsent(path,path);
                if (before != null && !before.equals(path)) throw new IOException("包内路径有大小写别名");
                if (visited.size() > 4096) throw new IOException("构建文件过多");
                reached.get(edge.side).add(path);
                byte[] bytes = source.read(path);
                if ((total += bytes.length) > 128L*1024*1024) throw new IOException("构建内容过大");
                if (edge.side != SERVER) {
                    String hash = Hashing.sha256().hashBytes(bytes).toString();
                    Version old = graph == null || newIdentities.contains(path) ? null : graph.files.get(path);
                    var next = old != null && old.sha256().equals(hash) ? old :
                            new Version(old == null ? UUID.randomUUID() : old.fileId(), UUID.randomUUID(), bytes.length, hash);
                    var oldVersion = versions.putIfAbsent(path,next);
                    if (oldVersion != null && !oldVersion.sha256().equals(hash))
                        throw new IOException("构建时文件已变化");
                }
                if (!edge.imports) continue;
                String suffix = path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
                Side parser = edge.side == COMMON ? CLIENT : edge.side;
                var reader = readers.get(parser + "/" + suffix);
                if (reader == null) {
                    if (!Set.of("png","jpg","jpeg","webp","css","txt","nbt").contains(suffix))
                        throw new IOException("缺少安全的依赖提取器 " + suffix);
                    continue;
                }
                var imports = reader.imports(PREFIX + path, bytes);
                if (edge.side == COMMON) {
                    var other = readers.get(SERVER + "/" + suffix);
                    if (other == null || !imports.equals(other.imports(PREFIX + path, bytes)))
                        throw new IOException("公共文件的双端导入不一致");
                }
                for (String ref : imports) {
                    String child = FileKey.resolve(PREFIX + path, PREFIX + path, ref,
                            key -> Set.of("common","components","shared").contains(key));
                    if (child.startsWith(PREFIX)) queue.add(new Edge(edge.side, child.substring(PREFIX.length()), true));
                    if (queue.size() > 16384) throw new IOException("导入关系过多");
                }
            }
            var shared = reached.get(COMMON);
            var front = reached.get(CLIENT);
            var back = reached.get(SERVER);
            if (!Collections.disjoint(shared, declared.get(CLIENT)) || !Collections.disjoint(shared, declared.get(SERVER))
                    || front.stream().anyMatch(p -> back.contains(p) && !shared.contains(p)))
                throw new IOException("跨端文件需要显式共享");
            back.addAll(shared);
            if (started != changes.get()) throw new IOException("校验中包内容已变化");
            UUID rev = !newPublicConfig && graph != null && graph.files.equals(versions) ? graph.revision : UUID.randomUUID();
            graph = new Graph(Collections.unmodifiableMap(versions), Collections.unmodifiableSet(back), rev);
            replaced.removeAll(newIdentities);
            confirmed = started;
            newPublicConfig = false;
            return graph;
        }

        DataObject transfer() throws IOException {
            var verified = graph();
            var list = new ArrayList<DataObject>();
            verified.files.forEach((name, version) -> list.add(codec.builder().put("path",name)
                    .put("fileId",version.fileId()).put("revision",version.revision())
                    .put("size",version.size()).put("sha256",version.sha256()).build()));
            return codec.builder().put("revision",verified.revision).put(COMMON_BUILD,common)
                    .put(CLIENT_BUILD,client).put("files",list).build();
        }

        byte[] publicConfig(byte[] original) {
            var json = JsonParser.parseString(new String(original, StandardCharsets.UTF_8)).getAsJsonObject();
            var output = new JsonObject();
            output.add(MANIFEST,json.get(MANIFEST));
            for (String key : List.of(COMMON_BUILD, CLIENT_BUILD)) {
                var filtered = new JsonObject();
                for (var name : (key.equals(COMMON_BUILD) ? common : client).values().keySet())
                    filtered.add(name,json.getAsJsonObject(key).get(name));
                output.add(key,filtered);
            }
            return output.toString().getBytes(StandardCharsets.UTF_8);
        }
    }
}
