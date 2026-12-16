package org.blackhuhu.commandsystem.subsystem.backend.build_config;

import com.mojang.logging.LogUtils;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.transfer.ControlPackTransfer;
import org.blackhuhu.commandsystem.subsystem.backend.command.BackendRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.*;
import org.blackhuhu.commandsystem.subsystem.database.client.ClientDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.file_source.BuildDocument;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.infrastructure.file_watch.FileWatcherImpl;

import java.io.IOException;
import java.util.concurrent.*;

/** 生命周期由宿主驱动。项目配置独立于账户，实际文件持有和烘焙仍绑定当前缓存。 */
public final class BuildRuntime implements AutoCloseable {
    private final DatabaseRegistryImpl db;
    private final BackendRegistryImpl backend;
    private final Side side;
    private final DataObject initial;
    /** 服务端主表没有玩家绑定。用既有存储机制隔离项目文件，绝不借用某个在线账号。 */
    private static final class ProjectFiles extends DatabaseRegistryImpl {
        private final Storage project = newStorage(DatabasePaths.serverCache().resolve("project"));
        private volatile boolean closed;

        ProjectFiles(DatabaseRegistryImpl master, DataObject initial) {
            super(master);
            project.init(initial);
        }
        @Override protected boolean valid() { return !closed && super.valid(); }
        @Override protected Storage storage(boolean create) { checkAccess(); return project; }
        @Override public void pollFileChanges() { project.pollFileChanges(); }
        @Override public void close() { closed = true; project.close(); }
    }

    private final ProjectFiles serverFiles;
    private final FileWatcherImpl watcher = new FileWatcherImpl();
    private BuildSession project;
    private volatile Cache cache;
    private BuildTable local;
    private CompletableFuture<BuildTable> loading;
    private boolean pending;
    private BuildSession selected;
    private boolean packReady;
    private long failures;
    public long failures() { return failures; }
    public boolean packReady() { return selected != null && selected.live() && packReady; }
    private ControlPackTransfer.Selected transfer;
    private final DirtyMarkTransfer changed = new DirtyMarkTransfer();
    private CompletableFuture<ControlPackTransfer.Selected.BuildView> request;
    private long retry;
    private DatabaseProtocol.Versions binding;
    private volatile boolean closed;

    public BuildRuntime(DatabaseRegistryImpl db, BackendRegistryImpl backend, Side side, DataObject initial) {
        this.db = db;
        this.backend = backend;
        this.side = side;
        this.initial = initial;
        serverFiles = side == Side.SERVER ? new ProjectFiles(db, initial) : null;
        try {
            watcher.watch(DatabasePaths.root().resolve(Build.FILE_NAME));
            local = BuildDocument.projectTable(db, null);
        } catch (IOException | RuntimeException error) {
            LogUtils.getLogger().warn("项目 Build 不可用，等待有效配置", error);
        }
    }

    public void tick() {
        if (closed) return;
        if (serverFiles != null) serverFiles.pollFileChanges();
        var source = serverFiles == null ? db : serverFiles;
        var current = source.cache();
        if (current != cache) {
            if (project != null) project.close();
            clearPack();
            cache = current;
            project = new BuildSession(side, Build.Scope.LOCAL, current, source, () -> !closed && cache == current);
            if (local != null) backend.build(project, local);
        }
        if (!watcher.poll().isEmpty()) pending = true;
        if (loading != null && loading.isDone()) {
            try {
                if (!pending) {
                    local = loading.join();
                    backend.build(project, local);
                }
            } catch (RuntimeException invalid) {
                LogUtils.getLogger().warn("项目入口更新失败，继续使用原版", invalid);
            } finally { loading = null; }
        }
        if (pending && loading == null) {
            pending = false;
            loading = CompletableFuture.supplyAsync(() -> BuildDocument.projectTable(db, initial),
                    task -> Thread.ofVirtual().name("project-build").start(task));
        }
        if (db instanceof ClientDatabaseRegistryImpl client) clientPack(client);
    }

    private void clientPack(ClientDatabaseRegistryImpl client) {
        var packs = client.packs();
        var version = packs.commandBinding();
        if (!java.util.Objects.equals(version,binding)) {
            clearPack();
            binding = version;
            if (version != null && packs.snapshot(null).currentKey().isPresent()) {
                transfer = packs.buildSource();
                var current = cache;
                selected = new BuildSession(side, Build.Scope.CONTROL_PACK, cache, client,
                        () -> !closed && current == cache && version.equals(packs.commandBinding()));
                changed.markDirty();
            }
        }
        if (selected == null) return;
        if (request != null && request.isDone()) {
            try {
                if (!changed.isDirty() && selected.live()) {
                    var view = request.join();
                    backend.build(selected, BuildTable.clientPack(view.commonBuild(), view.clientBuild()));
                    packReady = true;
                    retry = 0;
                }
            } catch (RuntimeException error) {
                failures++;
                if (retry == 0) LogUtils.getLogger().warn("读取公开 Build 失败，等待入口恢复", error);
                changed.markDirty();
                retry = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            } finally { request = null; }
        }
        if (request == null && System.nanoTime() >= retry && changed.markClean())
            request = transfer.build(changed).toCompletableFuture();
    }

    private void clearPack() {
        if (selected != null) selected.close();
        if (transfer != null) transfer.close();
        packReady = false;
        binding = null;
        request = null;
        transfer = null;
        selected = null;
        retry = 0;
        changed.markClean();
    }

    @Override public void close() {
        closed = true;
        watcher.close();
        clearPack();
        if (project != null) project.close();
        if (serverFiles != null) serverFiles.close();
    }
}
