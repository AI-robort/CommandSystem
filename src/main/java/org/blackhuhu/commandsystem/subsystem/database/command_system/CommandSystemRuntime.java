package org.blackhuhu.commandsystem.subsystem.database.command_system;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.html.file.ParsedFile;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseProtocol.PackSelection;
import org.blackhuhu.commandsystem.subsystem.database.control_pack.ControlPackRuntime;
import org.blackhuhu.commandsystem.subsystem.database.file_web.FileWebRuntime;
import org.blackhuhu.commandsystem.util.Side;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/** 本端业务快照和文件准备共用数据库生命周期。控制包文件的选择身份不能通过字符串重建。 */
public final class CommandSystemRuntime implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(CommandSystemRuntime.class);
    private static final String PREFIX = "pack://";
    private record Request(Object selection, String key) {}

    final CommandSystemReads reads;
    private final ControlPackRuntime packs;
    private final FileWebRuntime files;
    private final Map<Request, CompletableFuture<Boolean>> pending = new HashMap<>();
    private final DataObject success;
    private final DataObject failure;
    private volatile boolean closed;

    public CommandSystemRuntime(CommandSystemDataRegistryImpl registry, ControlPackRuntime packs,
                                FileWebRuntime files, DataObjectCodec objects) {
        this.packs = packs;
        this.files = files;
        success = objects.builder().put("success", true).build();
        failure = objects.builder().put("success", false).build();
        reads = new CommandSystemReads(registry, packs);
    }

    boolean active() { return !closed; }

    CompletionStage<DataObject> prepare(DataObject args, Supplier<PackSelection> binding) {
        if (packs.registry().side() != Side.CLIENT) throw new SecurityException("页面只能在客户端准备");
        if (args.values().size() != 1 || !args.values().containsKey("key")) {
            throw new IllegalArgumentException("准备请求只接受文件键 key");
        }
        String key = args.getString("key");
        if (!key.startsWith(PREFIX)) throw new IllegalArgumentException("控制包文件键需要 pack:// 前缀");
        String relative = key.substring(PREFIX.length());
        if (relative.contains(":") || relative.contains("\\") || relative.indexOf(0) >= 0) {
            throw new IllegalArgumentException("无效的包内文件键");
        }
        for (String part : relative.split("/", -1)) {
            if (part.isBlank() || part.equals(".") || part.equals("..")) throw new IllegalArgumentException("包内路径越界");
        }
        PackSelection selection;
        try {
            selection = binding.get();
        } catch (IllegalStateException | SecurityException absent) {
            return CompletableFuture.completedFuture(failure);
        }
        var request = new Request(selection.identity(), key);
        return start(request, selection, relative).thenApply(ready ->
                ready && selection.valid() && !closed ? success : failure);
    }

    /** 并发请求只占一份临时持有。每次请求得到独立的完成阶段，可单独取消。 */
    private synchronized CompletableFuture<Boolean> start(Request request, PackSelection selection, String relative) {
        if (closed) throw new IllegalStateException("数据读取已关闭");
        var existing = pending.get(request);
        if (existing != null) return existing;
        var future = packs.submit(() -> {
            if (closed || !selection.valid()) return false;
            try {
                String path = packs.file(selection, relative);
                Class<?> type = relative.endsWith(".html") ? ParsedFile.class : null;
                return files.prepare(request.key(), path, type, () -> !closed && selection.valid());
            } catch (IOException | IllegalArgumentException | SecurityException unavailable) {
                LOGGER.debug("无法准备控制包文件 {}", request.key(), unavailable);
                return false;
            }
        });
        pending.put(request, future);
        future.whenComplete((ready, error) -> {
            synchronized (this) { pending.remove(request, future); }
        });
        return future;
    }

    public void tick() { if (!closed) reads.tick(); }

    @Override public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
            pending.clear();
        }
        reads.close();
    }
}
