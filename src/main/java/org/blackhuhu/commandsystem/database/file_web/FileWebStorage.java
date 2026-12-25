package org.blackhuhu.commandsystem.database.file_web;

import org.blackhuhu.commandsystem.api.database.annotation.RegisterDataBridge;
import org.blackhuhu.commandsystem.api.database.file.FileWebDocumentParser;
import org.blackhuhu.commandsystem.api.database.file.FileWebParser;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.table.DataTable;
import org.blackhuhu.commandsystem.api.subsystem.control_pack.PackSource;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebImport;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.bridge.GuardedBridge;
import org.blackhuhu.commandsystem.database.file.BuildReaderImpl;
import org.blackhuhu.commandsystem.database.file.DefaultBuild;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.registry.RegisteredChildren;
import org.blackhuhu.commandsystem.database.registry.SharedChanges;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.jetbrains.annotations.ApiStatus;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** 同端共享解析结果。签发身份、订阅和授权视图只属于每一次申请。 */
@Version("1.0")
@RegisterDatabase(FileWebParser.ROOT)
public final class FileWebStorage implements DataStorage {
    private final WebGraphCache<WebGraph> graphs = new WebGraphCache<>();
    private final WebGraphCache<WebGraph.File> files = new WebGraphCache<>();
    private RegisteredChildren parsers;
    private BuildReaderImpl builds;
    private SharedChanges changes;

    /** 统一入口和依赖的逻辑地址，保留资源命名空间。空的 relative 表示入口本身。 */
    @ApiStatus.Internal
    public static String canonical(String address, String relative) {
        var path = WebPath.root(address);
        if (!relative.isEmpty()) path = path.relative(relative);
        return path.address();
    }

    /** 同端同一完整版本共用一个只读标识。标识只允许检查版本，不授予文件访问权。 */
    @ApiStatus.Internal
    public static BooleanSupplier revision(FileWebHandle handle) {
        return ((WebView) handle).revision();
    }

    /** 从授权的原始节点取回可由同一账号重新申请的完整逻辑地址。 */
    @ApiStatus.Internal
    public static String address(FileWebImport file) { return WebView.address(file); }

    /** 使用实际选版的声明，代码库无需维护支持脚本的文件后缀列表。 */
    @ApiStatus.Internal
    public static boolean providesScript(AccountTable issuer, String address) {
        var parser = issuer.declaration(List.of(FileWebParser.ROOT, WebPath.root(address).suffix()));
        return parser != null && FileWebDocumentParser.ScriptProvider.class.isAssignableFrom(parser.type());
    }

    /** 在读取前检查本端实际选中的后缀声明，不加载解析器，也不对建网失败做降级。 */
    @ApiStatus.Internal
    public static boolean supports(AccountTable issuer, BuildReaderImpl builds, String address) {
        return supports(issuer, builds, WebPath.root(address));
    }

    private static boolean supports(AccountTable issuer, BuildReaderImpl builds, WebPath root) {
        var parser = issuer.declaration(List.of(FileWebParser.ROOT, root.suffix()));
        return parser != null && FileWebParser.class.isAssignableFrom(parser.type())
                && (!root.resource() || builds.inMemory(root.suffix()));
    }

    /** 仅供已取得包内读取权限的本端业务使用。外部路径申请仍然走公共目录校验。 */
    private record PackageRoot(WebPath root, BooleanSupplier access) {}

    @ApiStatus.Internal
    public static DataHandle inPack(AccountTable issuer, BuildReaderImpl builds, PackSource source,
                                    String path, BooleanSupplier access) {
        var root = WebPath.inPack(source, path);
        if (!supports(issuer, builds, root)) return null;
        var input = new org.blackhuhu.commandsystem.util.data_object.DataObject()
                .withLocal(FileWebHandle.ROOT, new PackageRoot(root, access));
        return issuer.issueLocal(FileWebParser.ROOT, input);
    }

    @Override public void init(DataObject shared) {
        parsers = shared.get(CHILDREN).orElseThrow().toJava(RegisteredChildren.class);
        builds = shared.get(BUILD_READER).orElseThrow().toJava(BuildReaderImpl.class);
        changes = shared.get(CHANGES).orElseThrow().toJava(SharedChanges.class);
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) {
        if (key.isBlank() || !type.isInterface()) throw new IllegalArgumentException("需要有效的键和接口");
        for (var contract : required)
            if (!contract.isInterface()) throw new IllegalArgumentException("需要接口类型");
        var entry = parsers.declaration(key.toLowerCase(Locale.ROOT));
        if (entry == null || !type.isAssignableFrom(entry.type())) return false;
        for (var contract : required) if (!contract.isAssignableFrom(entry.type())) return false;
        return true;
    }

    @Override public FileWebParser child(String key) {
        var entry = parsers.declaration(key.toLowerCase(Locale.ROOT));
        return entry == null ? null : (FileWebParser) entry.get();
    }

    @Override public void saveOnRelease() {
        graphs.close();
        files.close();
    }

    @RegisterDataBridge
    private CompletionStage<DataObject> read(DataTable table, DataObject input, DirtyMarkTransfer dirty) {
        var request = input.get(FileWebHandle.ROOT).orElseThrow().toJava(Request.class);
        var branch = ((AccountTable) table).access();
        var allowed = request.allowed;
        BooleanSupplier access = () -> branch.getAsBoolean() && allowed.getAsBoolean();
        return CompletableFuture.supplyAsync(() -> {
            try {
                if (!access.getAsBoolean()) return IssuedHandle.error("REAPPLY");
                // 本次调用内每条路径只签发一次，缓存不持有这些账号权限。
                var grants = new HashMap<WebPath, DataHandle>();
                Function<WebPath, DataHandle> grant = path -> grants.computeIfAbsent(path, request::source);
                WebGraph graph = graphs.get(request.root, () -> {
                    String pack = request.root.pack(builds::hasResource);
                    var visited = new LinkedHashSet<String>();
                    try {
                        return new WebGraph(request.root, path -> {
                            if (!pack.equals(path.pack(builds::hasResource))) throw new WebGraphCache.Failure("INVALID_PATH");
                            if (path.origin() != null) visited.add(path.path());
                            return files.get(path, () -> parse(request, path, grant));
                        });
                    } catch (WebGraphCache.Failure failure) {
                        if (request.root.origin() == null || !"FILE_NOT_FOUND".equals(failure.getMessage())) throw failure;
                        // 同一文件的失败可被不同入口共享，尝试过的依赖只属于本次根图。
                        throw new WebGraphCache.Failure("FILE_NOT_FOUND", List.copyOf(visited));
                    }
                });
                // 等待同一任务的各个账号仍需分别复核来源，不沿用首个请求的权限。
                // 包内引用只能沿用同一包根，访问资格由本次选包和签发分支共同约束。
                if (request.root.origin() == null) {
                    for (var path : graph.nodes.keySet()) {
                        if (!(grant.apply(path).getBridges().get("read") instanceof GuardedBridge<?> bridge)
                                || !bridge.authorized()) return IssuedHandle.error("FORBIDDEN");
                    }
                }
                request.subscribe(graph, dirty, access);
                return new org.blackhuhu.commandsystem.util.data_object.DataObject()
                        .withLocal(FileWebHandle.ROOT, new WebView(graph, access));
            } catch (RuntimeException failure) {
                Throwable cause = failure;
                while (cause instanceof CompletionException && cause.getCause() != null) cause = cause.getCause();
                if (cause instanceof WebGraphCache.Failure error) {
                    var answer = IssuedHandle.error(error.getMessage());
                    if (!error.attempted.isEmpty()) return answer.withLocal("attempted", error.attempted);
                    return answer;
                }
                if (cause instanceof IllegalArgumentException) return IssuedHandle.error("INVALID_PATH");
                if (!access.getAsBoolean()) return IssuedHandle.error("REAPPLY");
                throw failure;
            }
        }, Thread::startVirtualThread);
    }

    private WebGraph.File parse(Request request, WebPath path, Function<WebPath, DataHandle> grant) {
        var parser = child(path.suffix());
        if (parser == null) throw new WebGraphCache.Failure("NO_PARSER");
        var signal = new WebGraphCache.Signal();
        DataObject data;
        if (path.origin() != null) {
            if (path.resource() && !builds.inMemory(path.suffix())) throw new WebGraphCache.Failure("NO_READER");
            try {
                data = path.origin().read(path.path(), signal.dirty);
            } catch (IOException failure) {
                throw new WebGraphCache.Failure("READ_FAILED");
            } catch (SecurityException denied) {
                throw new WebGraphCache.Failure("INVALID_PATH");
            }
        } else {
            var source = grant.apply(path);
            watchSource(request, path, signal);
            data = source.get("read", null).toCompletableFuture().join();
        }
        if (IssuedHandle.failed(data)) throw new WebGraphCache.Failure(data.get("errorCode").orElseThrow().toJava(String.class));
        try {
            return new WebGraph.File(path, signal, data, parser);
        } catch (IOException | IllegalArgumentException invalid) {
            throw new WebGraphCache.Failure("INVALID_IMPORT");
        }
    }

    private void watchSource(Request request, WebPath path, WebGraphCache.Signal signal) {
        if (path.resource()) {
            if (!builds.inMemory(path.suffix())) throw new WebGraphCache.Failure("NO_READER");
            changes.watchResource(List.of(DefaultBuild.KEY), signal.dirty);
        } else {
            try {
                var file = builds.publicFile(path.path());
                request.watch(file, signal.dirty);
            } catch (IOException | SecurityException invalid) {
                throw new WebGraphCache.Failure("INVALID_PATH");
            }
        }
    }

    private static final class Request {
        final WebPath root;
        final AccountTable issuer;
        final BooleanSupplier allowed;
        private volatile WebGraph current;
        private DirtyMarkTransfer.Link listener;

        Request(WebPath root, AccountTable issuer, BooleanSupplier allowed) {
            this.root = root;
            this.issuer = issuer;
            this.allowed = allowed;
        }

        DataHandle source(WebPath path) {
            var input = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("request", path.request()));
            try {
                var source = issuer.issueLocal(path.handle(), input);
                if (!source.getBridges().containsKey("read")) throw new WebGraphCache.Failure("FORBIDDEN");
                return source;
            } catch (IllegalStateException revoked) {
                throw new WebGraphCache.Failure("REAPPLY");
            }
        }

        void watch(Path file, DirtyMarkTransfer mark) {
            try {
                issuer.watcher().watch(file, mark);
            } catch (IllegalStateException revoked) {
                throw new WebGraphCache.Failure("REAPPLY");
            } catch (IOException failure) {
                throw new WebGraphCache.Failure("WATCH_FAILED");
            }
        }

        synchronized void subscribe(WebGraph graph, DirtyMarkTransfer dirty, BooleanSupplier access) {
            if (!access.getAsBoolean() || graph.signal.dirty.isDirty()) throw new WebGraphCache.Failure("REAPPLY");
            current = graph;
            listener = new DirtyMarkTransfer.Link(dirty, () -> current == graph && access.getAsBoolean());
            graph.signal.subscribe(listener.source());
            listener.activate();
        }
    }

    @Version("1.0")
    @RegisterDataHandle(value = FileWebParser.ROOT, localOnly = true)
    public static final class Handle {
        public static DataHandle getHandle(DataTable table, DataObject data) {
            if (data == null || !(table instanceof AccountTable issuer)) return table.handle(Map.of());
            var value = data.get(FileWebHandle.ROOT).filter(v -> !v.current().isNull())
                    .map(v -> v.toJava(Object.class)).orElse(null);
            Request request;
            if (value instanceof PackageRoot pack) {
                request = new Request(pack.root, issuer, pack.access);
            } else if (value instanceof String path) {
                try { request = new Request(WebPath.root(path), issuer, () -> true); }
                catch (IllegalArgumentException invalid) { return table.handle(Map.of()); }
            } else return table.handle(Map.of());
            var input = new org.blackhuhu.commandsystem.util.data_object.DataObject()
                    .withLocal(FileWebHandle.ROOT, request);
            var storage = table.bridges(FileWebParser.ROOT, FileWebStorage.class);
            return table.handle(Map.of("read", storage.watch((web, active, mark) ->
                    web.read(active, input, mark), request.allowed)));
        }
    }
}
