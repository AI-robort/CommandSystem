package org.blackhuhu.commandsystem.subsystem.DataBase;

import org.blackhuhu.commandsystem.api.database.file.FileWebParser;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebHandle;
import org.blackhuhu.commandsystem.database.bridge.GuardedBridge;
import org.blackhuhu.commandsystem.database.file.CommandSystemFiles;
import org.blackhuhu.commandsystem.database.file_web.FileWebStorage;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.database.table.AccountTable;
import org.blackhuhu.commandsystem.subsystem.file_save.defaults.BuildFiles;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** 只在签发的桥内存活。通过调用方自己的本端文件句柄取得规则，按文件版本复用。 */
final class GestureSource {
    record Result(GestureRules rules, String error) {}

    private static final class Failure extends RuntimeException {
        private static final long serialVersionUID = 1L;
        Failure(String code) { super(code); }
    }

    private final AccountTable issuer;
    private final String path, build;
    private volatile Version active;
    private CompletableFuture<Result> loading;

    private GestureSource(AccountTable issuer, String path, String build) {
        this.issuer = issuer;
        this.path = path;
        this.build = build;
    }

    static GestureSource bind(AccountTable issuer, DataObject request) {
        if (request.get("path").isPresent())
            return new GestureSource(issuer, address(text(request, "path")), null);
        return new GestureSource(issuer, null, text(request, "build"));
    }

    private static String text(DataObject input, String name) {
        var value = input.get(name).filter(v -> !v.current().isNull()).map(v -> v.toJava(Object.class)).orElse(null);
        if (!(value instanceof String key) || key.isBlank() || !key.equals(key.strip()) || key.indexOf('\0') >= 0)
            throw new IllegalArgumentException("无效的 " + name);
        return key;
    }

    private static String address(String path) {
        if (!path.toLowerCase(Locale.ROOT).endsWith(".json") || path.equalsIgnoreCase("build.json"))
            throw new IllegalArgumentException("需要 JSON 地址");
        String result = FileWebStorage.canonical(path, "");
        if (result.equalsIgnoreCase("build.json")) throw new IllegalArgumentException("不能把根清单当作操作表");
        return result;
    }

    synchronized CompletionStage<Result> read(GestureStorage storage, DirtyMarkTransfer dirty) {
        var cached = active;
        if (cached != null && cached.fresh()) return CompletableFuture.completedStage(cached.result);
        if (loading != null && !loading.isDone()) return loading.minimalCompletionStage();
        var task = CompletableFuture.supplyAsync(() -> load(storage, dirty, cached), Thread::startVirtualThread);
        loading = task;
        task.whenComplete((ignored, failure) -> {
            synchronized (this) { if (loading == task) loading = null; }
        });
        return task.minimalCompletionStage();
    }

    private Result load(GestureStorage storage, DirtyMarkTransfer dirty, Version previous) {
        var next = new Version();
        try {
            next.file = path != null ? path : next.fromBuild();
            boolean fallback = previous != null && previous.file.equals(next.file) && previous.authorized();
            // 语法错误时文件网没有可订阅的节点。先接入同一公共监听，成功后仅保留文件网的订阅。
            if (fallback && !next.file.startsWith("resource:")) {
                next.repair = new DirtyMarkTransfer(() -> {
                    if (active == next && next.repair != null) dirty.markDirty();
                });
                issuer.watcher().watch(storage.localFile(next.file), next.repair);
            }
            try {
                next.result = new Result(next.compile(storage), null);
            } catch (Failure failure) {
                if (!fallback) throw failure;
                if ("READ_FAILED".equals(failure.getMessage())) {
                    // 直接读资源包时没有上级入口可通知重载，使用本端根清单的资源依赖。
                    if (next.repair == null && build == null)
                        next.read(CommandSystemFiles.KEY, "request", "build.json");
                } else if (!"INVALID_BINDINGS".equals(failure.getMessage())) throw failure;
                next.result = previous.result;
            }
            if (!next.fresh()) return new Result(null, "REAPPLY");
            active = next;
            if (previous != null) previous.dependencies.forEach(bridge -> bridge.onDirty(null));
            for (var bridge : next.dependencies) bridge.onDirty(() -> {
                if (active == next) dirty.markDirty();
            });
            return next.fresh() ? next.result : new Result(null, "REAPPLY");
        } catch (Failure failure) {
            return new Result(null, failure.getMessage());
        } catch (IOException | IllegalArgumentException | SecurityException invalid) {
            return new Result(null, "INVALID_PATH");
        } catch (IllegalStateException revoked) {
            return new Result(null, "REAPPLY");
        }
    }

    private final class Version {
        final List<GuardedBridge<?>> dependencies = new ArrayList<>();
        String file;
        Result result;
        DirtyMarkTransfer repair;

        boolean authorized() {
            return issuer.valid() && dependencies.stream().allMatch(GuardedBridge::authorized);
        }

        boolean fresh() {
            if (!issuer.valid() || repair != null && repair.isDirty()) return false;
            for (var bridge : dependencies)
                if (!bridge.authorized() || bridge.getDirtyMark().getAsBoolean()) return false;
            return true;
        }

        GestureRules compile(GestureStorage storage) {
            var reply = read(FileWebParser.ROOT, FileWebHandle.ROOT, file);
            var web = reply.get(FileWebHandle.ROOT).orElseThrow().toJava(FileWebHandle.class);
            repair = null;
            try {
                return storage.compile(web);
            } catch (IllegalArgumentException invalid) {
                throw new Failure("INVALID_BINDINGS");
            }
        }

        DataObject read(String name, String field, String value) {
            var input = new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of(field, value));
            var handle = issuer.issueLocal(name, input);
            var answer = handle.get("read", null).toCompletableFuture().join();
            if (IssuedHandle.failed(answer)) throw new Failure(text(answer, "errorCode"));
            if (!(handle.getBridges().get("read") instanceof GuardedBridge<?> bridge) || !bridge.authorized())
                throw new Failure("REAPPLY");
            dependencies.add(bridge);
            return answer;
        }

        /** 仅读取入口 JSON 的 keybindings，避免展开入口的其余 import 或订阅页面样式。 */
        String fromBuild() {
            var manifest = read(CommandSystemFiles.KEY, "request", "build.json");
            if (manifest.get(build).isEmpty()) throw new Failure("KEY_NOT_FOUND");
            String ref = text(manifest, build);
            if (!ref.startsWith(CommandSystemFiles.KEY + ":") && !ref.startsWith("resource:"))
                throw new Failure("INVALID_REFERENCE");
            String entry = address(ref);
            var data = entry.startsWith("resource:")
                    ? read("resource", "request", entry.substring("resource:".length()))
                    : read(CommandSystemFiles.KEY, "request", entry);
            if (data.get("keybindings").isEmpty()) throw new Failure("KEY_NOT_FOUND");
            String relative = text(data, "keybindings");
            if (!BuildFiles.relativeFile(relative)) throw new Failure("INVALID_PATH");
            return address(FileWebStorage.canonical(entry, relative));
        }
    }
}
