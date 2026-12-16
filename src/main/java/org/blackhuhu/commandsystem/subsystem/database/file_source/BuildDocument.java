package org.blackhuhu.commandsystem.subsystem.database.file_source;

import com.mojang.logging.LogUtils;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.subsystem.database.DatabasePaths;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.FileSystemModule;
import org.blackhuhu.commandsystem.subsystem.database.server.ServerDatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.backend.build_config.BuildTable;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.DataObjectContents;
import org.blackhuhu.commandsystem.util.data_object.JsonData;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Optional;

/** 文件系统内部的原始配置。每次加载新建候选，字段仅保存在所属端，不参与业务分发。 */
public abstract class BuildDocument implements Module {
    static final int MAX_BYTES = 4 * 1024 * 1024;
    private DataObject snapshot;

    @Override public final void init(DataObject data) {
        if (snapshot != null) throw new IllegalStateException("不能重写已发布的构建配置");
        snapshot = DataObjectContents.readOnly(data);
    }

    final DataObject snapshot() { return snapshot; }

    /** 从主表取已装配的项目声明。逻辑端由主表决定，业务查询不能指定另一端。 */
    public static BuildTable projectTable(DatabaseRegistryImpl host, DataObject reload) {
        var files = FileSystemModule.filesOf(host);
        var registered = (BuildDocument) files.get(Build.KEY, Module.class).orElseThrow();
        var document = reload == null ? registered : project(registered.getClass(), reload, registered);
        if (reload != null && document == registered) throw new IllegalStateException("无有效项目配置");
        var side = host instanceof ServerDatabaseRegistryImpl
                ? Side.SERVER : Side.CLIENT;
        return BuildTable.of(Build.Scope.LOCAL, side, document.snapshot);
    }

    static BuildDocument parse(Class<? extends BuildDocument> type, byte[] bytes, DataObjectCodec codec)
            throws IOException {
        String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        var handle = new ModuleHandle<>(type);
        handle.init(JsonData.parse(json, codec));
        return handle.get();
    }

    /** 仅补齐项目根下缺失的配置。用户已有文件即使无效也不覆盖。 */
    public static synchronized BuildDocument project(Class<? extends BuildDocument> type, DataObject initial,
                                                      BuildDocument previous) {
        Path root = DatabasePaths.root();
        Path path = root.resolve(Build.FILE_NAME);
        var codec = DataObjectContents.codecOf(initial).orElseThrow();
        try {
            DatabasePaths.requireDirectory(root);
            if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
                try { Files.writeString(path, "{}\n", StandardOpenOption.CREATE_NEW); }
                catch (FileAlreadyExistsException ignored) { /* 其他启动过程已创建，仍须按普通文件校验。 */ }
            }
            return parse(type, PackIndex.localBytes(path, MAX_BYTES), codec);
        } catch (IOException | IllegalArgumentException | SecurityException bad) {
            LogUtils.getLogger().warn("无法加载项目配置 {}，保留上一份有效数据，原因为 {}", path, bad.getMessage());
            if (previous != null) return previous;
            // 首次启动遇到坏文件，也保留已选版的声明，供修复后按原类型重新加载。
            var empty = new ModuleHandle<>(type);
            empty.init(codec.builder().build());
            return empty.get();
        }
    }

    @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    @Override public <T> Optional<T> get(String key, Class<T> type, Class<?>... required) { return Optional.empty(); }
    @Override public boolean release(String key) { return false; }
    @Override public void saveOnRelease() {}
}
