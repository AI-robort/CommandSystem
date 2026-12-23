package org.blackhuhu.commandsystem.subsystem.lua;

import org.blackhuhu.commandsystem.api.database.file.FileWebParser;
import org.blackhuhu.commandsystem.api.subsystem.lua.LuaKernel;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebImport;
import org.blackhuhu.commandsystem.backend.command.CommandDispatcher;
import org.blackhuhu.commandsystem.backend.command.CommandScope;
import org.blackhuhu.commandsystem.database.bridge.GuardedBridge;
import org.blackhuhu.commandsystem.database.file_web.FileWebStorage;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;
import org.squiddev.cobalt.Prototype;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

/** 每端一份代码库。只缓存公共文件网版本和编译原型，不共享账号、运行环境或闭包。 */
@ApiStatus.Internal
public final class LuaCodeLibrary {
    public static final class Failure extends RuntimeException {
        public final String code;
        public Failure(String code, String detail) {
            super(detail);
            this.code = code;
        }
    }

    /** 当前调用只按别名逐级定位。每个依赖都来自同一份已完整发布的文件网。 */
    public static final class Page {
        // 每个已发布页以对象身份区分版本，避免递归比较整张依赖图。
        private final LuaKernel owner;
        private final String path;
        private final Prototype prototype;
        private final Map<String, Page> imports;

        private Page(LuaKernel owner, String path, Prototype prototype, Map<String, Page> imports) {
            this.owner = owner;
            this.path = path;
            this.prototype = prototype;
            this.imports = imports;
        }

        public String path() { return path; }
        boolean belongsTo(LuaKernel kernel) { return owner == kernel; }
        public Prototype prototype() { return prototype; }
        public Map<String, Page> imports() { return imports; }

        public Page resolve(List<String> aliases) {
            Page page = this;
            for (String alias : aliases) {
                page = page.imports.get(alias);
                if (page == null) throw new Failure("LUA_IMPORT_NOT_FOUND", alias);
            }
            return page;
        }
    }

    public record Program(BooleanSupplier current, Page root, LuaFunctions functions) {}
    private record Compiled(String source, Page page) {}
    private final Map<String, Program> programs = new ConcurrentHashMap<>();
    private final Map<String, Compiled> files = new ConcurrentHashMap<>();
    private final LuaKernel kernel;
    private final LuaFunctions functions;
    private final LuaScheduler scheduler;
    private final CommandDispatcher dispatcher;

    public LuaCodeLibrary(LuaKernel kernel, Side side, CommandDispatcher dispatcher) {
        this.kernel = kernel;
        this.dispatcher = dispatcher;
        functions = new LuaFunctions(side);
        kernel.bind(side, functions.bindings());
        scheduler = new LuaScheduler(kernel.side());
    }

    public LuaFunctions functions() { return functions; }

    public LuaEnvironment newEnvironment() { return new LuaEnvironment(kernel); }

    public LuaScheduler.Lane newLane() { return scheduler.newLane(); }
    public CommandScope signer(CallIdentity identity) { return dispatcher.luaSigner(identity); }

    /** 文件网的签发和本端视图随本次调用方保留，绝不放进跨账号的缓存。 */
    public static final class Source {
        private final AccountTable issuer;
        private final String path;
        private DataHandle handle;
        private FileWebHandle view;

        public Source(AccountTable issuer, String path) {
            this.issuer = issuer;
            this.path = FileWebStorage.canonical(path, "");
            if (!this.path.toLowerCase(Locale.ROOT).endsWith(".lua"))
                throw new IllegalArgumentException("Lua 入口必须是 .lua 文件");
        }

        public String path() { return path; }

        private synchronized CompletionStage<FileWebHandle> open(DirtyMarkTransfer dirty) {
            if (handle == null) {
                var input = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of(FileWebHandle.ROOT, path));
                handle = issuer.issueLocal(FileWebParser.ROOT, input);
                if (dirty != null && handle.getBridges().get("read") instanceof GuardedBridge<?> bridge)
                    bridge.onDirty(dirty::markDirty);
            }
            var bridge = handle.getBridges().get("read");
            if (view != null && bridge instanceof GuardedBridge<?> granted && granted.authorized()
                    && !bridge.getDirtyMark().getAsBoolean() && FileWebStorage.revision(view).getAsBoolean())
                return CompletableFuture.completedStage(view);
            return handle.get("read", null).thenApply(result -> {
                if (IssuedHandle.failed(result))
                    throw new Failure(result.get("errorCode").orElseThrow().toJava(String.class), path);
                var web = result.get(FileWebHandle.ROOT).orElseThrow().toJava(FileWebHandle.class);
                synchronized (this) { view = web; }
                return web;
            });
        }
    }

    public CompletionStage<Program> load(Source source, DirtyMarkTransfer dirty) {
        return source.open(dirty).thenApplyAsync(web -> {
            var version = FileWebStorage.revision(web);
            return programs.compute(source.path, (path, old) -> {
                if (!version.getAsBoolean()) throw new Failure("REAPPLY", path);
                if (old != null && old.current == version) return old;
                Page root = link(path, web.root(), version);
                if (!version.getAsBoolean()) throw new Failure("REAPPLY", path);
                return new Program(version, root, functions());
            });
        }, Thread::startVirtualThread);
    }

    private static final class Visit {
        final FileWebImport node;
        final Iterator<FileWebImport> children;
        Visit(FileWebImport node) {
            this.node = node;
            children = node.children().iterator();
        }
    }

    /** 后序遍历使子页先就绪。共享依赖只连接一次，当前路径上的回边才构成循环。 */
    private Page link(String root, FileWebImport first, BooleanSupplier current) {
        var pending = new ArrayDeque<Visit>();
        var visiting = new HashSet<String>();
        var pages = new IdentityHashMap<FileWebImport, Page>();
        pending.push(new Visit(first));
        visiting.add(first.path());
        while (!pending.isEmpty()) {
            var visit = pending.peek();
            if (visit.children.hasNext()) {
                var child = visit.children.next();
                if (pages.containsKey(child)) continue;
                if (!visiting.add(child.path())) throw new Failure("LUA_IMPORT_CYCLE", child.path());
                pending.push(new Visit(child));
                continue;
            }
            var node = visit.node;
            var data = node.data();
            var names = data.get("import").orElseThrow().toJava(DataObject.class);
            var links = new LinkedHashMap<String, Page>();
            for (String alias : names.values().keySet()) {
                var child = node.getNickname(alias).orElseThrow(() -> new Failure("LUA_IMPORT_NOT_FOUND", alias));
                links.put(alias, pages.get(child));
            }
            String file = FileWebStorage.canonical(root, node.path());
            String source = data.get("source").orElseThrow().toJava(String.class);
            // 不同入口可以到达同一页。别名及其目标版本也一致时，复用页身份和账号内的初始化结果。
            var compiled = files.compute(file, (path, old) -> {
                if (!current.getAsBoolean()) throw new Failure("REAPPLY", path);
                boolean unchanged = old != null && old.source.equals(source);
                if (unchanged && old.page.imports.equals(links)) return old;
                var prototype = unchanged ? old.page.prototype : kernel.compile(path, source);
                if (!current.getAsBoolean()) throw new Failure("REAPPLY", path);
                return new Compiled(source, new Page(kernel, path, prototype, Map.copyOf(links)));
            });
            pages.put(node, compiled.page);
            visiting.remove(node.path());
            pending.pop();
        }
        return pages.get(first);
    }

    public void clear() {
        scheduler.close();
        programs.clear();
        files.clear();
    }
}
