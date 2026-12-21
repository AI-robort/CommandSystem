package org.blackhuhu.commandsystem.database.table;

import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.storage.StartupPlan;
import org.blackhuhu.commandsystem.api.database.storage.StartupPlan.Target;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

/** 一次世界启动只读取系统表的入口。加载可以并发，所有 start 都在调用本方法的服务端线程执行。 */
public final class StorageStartup {
    private static final System.Logger LOG = System.getLogger(StorageStartup.class.getName());
    private record Pending(AccountTable owner, CompletableFuture<DataStorage> initialized) {}

    private StorageStartup() {}

    public static void run(AccountTable system, Function<UUID, AccountTable> lookup, Consumer<BooleanSupplier> pump) {
        var finished = new CompletableFuture<Void>();
        try {
            var entrance = new Target(system.getAccount(), List.of(StartupPlan.KEY));
            var first = system.slot(entrance.path()).prepareStart(finished);
            pump.accept(first::isDone);
            StartupPlan plan;
            List<Target> targets;
            try {
                plan = (StartupPlan) first.join();
                targets = plan.targets();
            } catch (RuntimeException failure) {
                LOG.log(System.Logger.Level.ERROR, "系统启动清单读取失败，本次跳过恢复", failure);
                return;
            }
            var pending = new LinkedHashMap<Target, Pending>();
            for (var target : targets) {
                if (target.path().equals(entrance.path()) || pending.containsKey(target)) continue;
                var table = lookup.apply(target.account());
                if (table == null) {
                    LOG.log(System.Logger.Level.WARNING, "跳过已不存在的恢复账号 " + target.account());
                    continue;
                }
                pending.put(target, new Pending(table, table.slot(target.path()).prepareStart(finished)));
            }

            // 所有账号共用一道屏障。即使某项初始化失败，也等其余任务完成。
            var all = CompletableFuture.allOf(pending.values().stream().map(Pending::initialized)
                    .toArray(CompletableFuture[]::new));
            pump.accept(all::isDone);
            var failed = new HashSet<UUID>();
            pending.forEach((target, task) -> {
                try {
                    task.initialized().join();
                } catch (CompletionException failure) {
                    failed.add(target.account());
                    LOG.log(System.Logger.Level.ERROR, "恢复初始化失败，跳过本账号 " + target, failure);
                }
            });

            pending.forEach((target, task) -> {
                if (!failed.contains(target.account()) && lookup.apply(target.account()) == task.owner())
                    start(target, task.initialized().join());
            });
            if (!failed.contains(entrance.account()) && lookup.apply(entrance.account()) == system) start(entrance, plan);
        } finally {
            finished.complete(null);
        }
    }

    private static void start(Target target, DataStorage storage) {
        try {
            storage.start();
        } catch (RuntimeException failure) {
            LOG.log(System.Logger.Level.ERROR, "恢复运行失败 " + target, failure);
        }
    }
}
