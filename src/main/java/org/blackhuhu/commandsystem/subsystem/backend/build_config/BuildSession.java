package org.blackhuhu.commandsystem.subsystem.backend.build_config;

import com.mojang.logging.LogUtils;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BuildModule;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.BuildEntry;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.util.Side;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** 一个来源的一代绑定。任务按后端句柄和实际读取过的键失效，注册名不参与数据选择。 */
public final class BuildSession implements AutoCloseable {
    private record Key(String module, String entry) {}
    private final Side side;
    private final Build.Scope scope;
    private final Cache cache;
    private final DatabaseRegistry database;
    private final BooleanSupplier authorized;
    private final Map<ModuleHandle<?>, Run> runs = new IdentityHashMap<>();
    private final List<Runnable> cleanup = new ArrayList<>();
    private volatile boolean closed;

    public BuildSession(Side side, Build.Scope scope, Cache cache, DatabaseRegistry database,
                        BooleanSupplier authorized) {
        if (side == Side.COMMON) throw new IllegalArgumentException("需要具体构建端");
        this.side = Objects.requireNonNull(side);
        this.scope = Objects.requireNonNull(scope);
        this.cache = Objects.requireNonNull(cache);
        this.database = database;
        this.authorized = Objects.requireNonNull(authorized);
    }

    public boolean live() { return !closed && authorized.getAsBoolean(); }

    /** 内置模块取得宿主固定的本端来源，不能通过配置选择账号。 */
    public static BuildSession owner(Build view) {
        if (!(view instanceof Reader reader)) throw new IllegalArgumentException("缺少宿主构建上下文");
        reader.requireActive();
        return reader.owner();
    }

    public DatabaseRegistry database() {
        if (!live() || database == null) throw new IllegalStateException("构建来源已失效");
        return database;
    }

    public synchronized void onClose(Runnable close) {
        if (!live()) throw new IllegalStateException("构建来源已关闭");
        cleanup.add(close);
    }

    private final class Reader implements Build {
        final BuildTable table;
        final Set<Key> reads = ConcurrentHashMap.newKeySet();
        volatile boolean active = true;

        Reader(BuildTable table) { this.table = table; }
        BuildSession owner() { return BuildSession.this; }
        void requireActive() {
            if (!active || !live()) throw new IllegalStateException("构建视图已失效");
        }
        @Override public Scope scope() { requireActive(); return scope; }
        @Override public Optional<DataObject> read(String moduleKey) {
            requireActive();
            reads.add(new Key(moduleKey, null));
            return Optional.ofNullable(table.group(moduleKey));
        }
        @Override public Optional<BuildEntry> read(String moduleKey, String entryKey) {
            requireActive();
            reads.add(new Key(moduleKey, entryKey));
            return Optional.ofNullable(table.entry(moduleKey, entryKey));
        }
        boolean unchanged(BuildTable next) {
            if (next == table) return true;
            for (var k : reads) if (!table.same(next, k.module, k.entry)) return false;
            return !active;
        }
    }

    private record Run(Reader view, CompletableFuture<Void> result) {}

    public CompletionStage<Void> update(Side hostSide, BuildTable table, Collection<ModuleHandle<?>> modules,
                                         Consumer<Module> bind) {
        if (hostSide != side || table.side() != side || table.scope() != scope || !live())
            throw new IllegalStateException("构建端或来源不匹配");
        var pending = new ArrayList<CompletableFuture<Void>>();
        for (var handle : modules) {
            if (!BuildModule.class.isAssignableFrom(handle.type())) continue;
            Run next;
            synchronized (this) {
                if (closed) throw new IllegalStateException("构建会话已关闭");
                Run previous = runs.get(handle);
                if (previous != null && previous.view.unchanged(table) && !previous.result.isCompletedExceptionally()) {
                    pending.add(previous.result);
                    continue;
                }
                if (previous != null) previous.view.active = false;
                next = new Run(new Reader(table), new CompletableFuture<>());
                runs.put(handle, next);
            }
            pending.add(next.result);
            handle.invoke(module -> {
                bind.accept(module);
                next.view.requireActive();
                return ((BuildModule) module).build(next.view, cache);
            }).whenComplete((ignored, error) -> {
                boolean current = next.view.active && live();
                next.view.active = false;
                if (!current) next.result.cancel(false);
                else if (error != null) {
                    LogUtils.getLogger().warn("后端构建失败 {} / {}", scope, handle.type().getName(), error);
                    next.result.completeExceptionally(error);
                } else next.result.complete(null);
            });
        }
        return CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new));
    }

    @Override public void close() {
        List<Runnable> tasks;
        synchronized (this) {
            if (closed) return;
            closed = true;
            runs.values().forEach(run -> run.view.active = false);
            runs.clear();
            tasks = List.copyOf(cleanup);
            cleanup.clear();
        }
        for (Runnable release : tasks.reversed()) {
            try { release.run(); }
            catch (RuntimeException error) { LogUtils.getLogger().warn("关闭构建资源失败", error); }
        }
    }
}
