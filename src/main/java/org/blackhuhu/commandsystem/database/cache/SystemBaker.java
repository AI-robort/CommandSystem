package org.blackhuhu.commandsystem.database.cache;

import org.blackhuhu.commandsystem.api.database.cache.BakeService;
import org.blackhuhu.commandsystem.database.account.Binding;
import org.blackhuhu.commandsystem.database.bridge.GuardedBridge;
import org.blackhuhu.commandsystem.database.registry.DatabaseRegistryImpl;

import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** 预热和日常读取走完全相同的权限与缓存路径。 */
public record SystemBaker(DatabaseRegistryImpl registry, Binding system) implements BakeService {
    public void warmUp() {
        bake().whenComplete((ignored, failure) -> {
            if (failure != null) System.getLogger(SystemBaker.class.getName())
                    .log(System.Logger.Level.WARNING, "数据库预热失败", failure);
        });
    }

    @Override public CompletionStage<Void> bake() {
        var calls = new ArrayList<CompletableFuture<?>>();
        for (var key : registry.bakeKeys()) {
            var handle = registry.issue(system, key, null);
            for (var bridge : handle.getBridges().values()) {
                if (bridge instanceof GuardedBridge read && read.bakeable() && read.accepts(null))
                    calls.add(read.call(null).toCompletableFuture());
            }
        }
        return CompletableFuture.allOf(calls.toArray(CompletableFuture[]::new));
    }
}
