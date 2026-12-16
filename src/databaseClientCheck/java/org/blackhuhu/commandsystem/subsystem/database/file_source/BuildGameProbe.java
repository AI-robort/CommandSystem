package org.blackhuhu.commandsystem.subsystem.database.file_source;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.backend.*;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.sub_system.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.subsystem.backend.build_config.BuildSession;
import org.blackhuhu.commandsystem.subsystem.backend.command.BackendBinding;
import org.blackhuhu.commandsystem.util.Side;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.*;

/** 仅在集成服检查源集核对内部快照，不将原始包数据暴露给业务查询。 */
@Version("1.0.0")
@BackendMethod(key = "buildProbe", side = Side.COMMON)
public final class BuildGameProbe implements BuildModule, BackendBinding {
    private static final Set<String> passed = ConcurrentHashMap.newKeySet();
    private Side side;
    private static volatile FileWeb projectWeb;

    public static FileWeb projectWeb() { return java.util.Objects.requireNonNull(projectWeb); }

    public static boolean verified() {
        return passed.containsAll(Set.of("LOCAL/CLIENT", "LOCAL/SERVER", "CONTROL_PACK/CLIENT", "CONTROL_PACK/SERVER"));
    }

    @Override public void bind(Side side, BackendRegistry owner) { this.side = side; }

    @Override public CompletionStage<Void> build(Build build, Cache cache) {
        if (side == Side.CLIENT && build.scope() == Build.Scope.LOCAL) {
            var owner = BuildSession.owner(build);
            projectWeb = owner.database().get(FileWeb.KEY, FileWeb.class).orElseThrow();
            owner.onClose(() -> projectWeb = null);
        }
        var setting = build.read("settings", "probe");
        if (setting.isEmpty()) return CompletableFuture.completedFuture(null);
        var entry = setting.get();
        var db = BuildSession.owner(build).database();
        boolean client = side == Side.CLIENT;
        if (build.read("gui").isPresent() != client || build.read("lua").isPresent() == client
                || build.read("server_build").isPresent() || build.read("manifest").isPresent()
                || entry.params().getInt("limit") != 7)
            throw new IllegalStateException("Build 未正确隔离逻辑端或入口参数");
        String key = build.scope() + "/" + side;
        return db.readFile(entry.path(), null).thenAccept(file -> {
            String body = new String(file.bytes(), StandardCharsets.UTF_8);
            if (!body.equals("{\"import\":\"missing.txt\"}")
                    || db.get(FileWeb.KEY, FileWeb.class).orElseThrow().getNode(entry.path()).isPresent())
                throw new IllegalStateException("普通入口不应解释 import 或持有文件网根");
            passed.add(key);
        });
    }

    @Override public void init(DataObject data) {}
    @Override public void saveOnRelease() {}
    @Override public boolean has(String key, Class<?> type, Class<?>... also) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... also) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
    public static DataObject read(Module parent) {
        return ((BuildDocument) parent.get(Build.KEY, Module.class).orElseThrow()).snapshot();
    }
}
