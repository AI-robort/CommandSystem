package org.blackhuhu.commandsystem.subsystem.lua;

import org.blackhuhu.commandsystem.api.database.file.FileWebParser;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DataHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebHandle;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebImport;
import org.blackhuhu.commandsystem.database.bridge.GuardedBridge;
import org.blackhuhu.commandsystem.database.file_web.FileWebStorage;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;
import org.squiddev.cobalt.LuaError;
import org.squiddev.cobalt.LuaState;
import org.squiddev.cobalt.Prototype;
import org.squiddev.cobalt.compiler.CompileException;
import org.squiddev.cobalt.compiler.LuaC;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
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
    public record Page(String path, Prototype prototype, Map<String, Page> imports) {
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
    private record Compiled(String source, Prototype prototype) {}
    private final Map<String, Program> programs = new ConcurrentHashMap<>();
    private final Map<String, Compiled> files = new ConcurrentHashMap<>();
    private final LuaFunctions functions;

    public LuaCodeLibrary(Side side) { functions = new LuaFunctions(side); }

    public LuaFunctions functions() { return functions; }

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
                Page root = link(path, web.root());
                if (!version.getAsBoolean()) throw new Failure("REAPPLY", path);
                return new Program(version, root, functions);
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
    private Page link(String root, FileWebImport first) {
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
            var compiled = files.compute(file, (path, old) -> old != null && old.source.equals(source)
                    ? old : compile(path, source));
            pages.put(node, new Page(file, compiled.prototype, Map.copyOf(links)));
            visiting.remove(node.path());
            pending.pop();
        }
        return pages.get(first);
    }

    private static Compiled compile(String path, String source) {
        try {
            var input = new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8));
            return new Compiled(source, LuaC.compile(new LuaState(), input, "@" + path));
        } catch (CompileException | LuaError problem) {
            throw new Failure("LUA_COMPILE_ERROR", path + " " + problem.getMessage());
        }
    }

    public void clear() {
        programs.clear();
        files.clear();
    }
}
