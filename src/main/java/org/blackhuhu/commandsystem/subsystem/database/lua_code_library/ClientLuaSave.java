package org.blackhuhu.commandsystem.subsystem.database.lua_code_library;

import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.neoforged.neoforge.common.IOUtilities;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.subsystem.database.DatabaseRegistryImpl;
import org.blackhuhu.commandsystem.subsystem.database.command_system.CommandSystemFiles;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 客户端运行期只读档一次，切换服务器不重复提交。存档目录独立于脚本文件网。 */
public final class ClientLuaSave {
    private static final Logger LOGGER = LoggerFactory.getLogger(ClientLuaSave.class);

    private final Path file;
    private final DataObjectCodec objects;
    private boolean attempted;
    private boolean writable;
    private boolean savedRefs;

    public ClientLuaSave(Path file, DataObjectCodec objects) {
        this.file = file.toAbsolutePath().normalize();
        this.objects = Objects.requireNonNull(objects);
    }

    /** 数据库和后端均就绪后调用。空档、首次启动均不实例化代码库。 */
    public synchronized void load(DatabaseRegistry database) {
        if (attempted) return;
        attempted = true;
        try (var stream = CommandSystemFiles.openSave(file)) {
            if (stream != null) {
                var tag = NbtIo.readCompressed(stream, NbtAccounter.unlimitedHeap());
                var snapshot = LuaSaveCodec.decode(tag, objects);
                savedRefs = !snapshot.refs().isEmpty();
                if (savedRefs) {
                    var library = database.get(LuaCodeLibrary.KEY, LuaCodeLibrary.class)
                            .orElseThrow(() -> new IllegalStateException("客户端 Lua 代码库未登记"));
                    library.restore(snapshot);
                    library.replayPendingCalls();
                }
            }
            writable = true;
        } catch (IOException | RuntimeException failure) {
            LOGGER.error("客户端 Lua 存档读取失败，本次运行将保留原文件 {}", file, failure);
        }
    }

    /** 退出游戏时在取消帧和释放数据库前调用。未成功读档时禁止覆盖原文件。 */
    public synchronized void save(DatabaseRegistry database) {
        if (!writable) return;
        try {
            if (!(database instanceof DatabaseRegistryImpl local)) {
                throw new IllegalArgumentException("无法取得客户端数据库的已加载代码库");
            }
            var snapshot = local.luaSnapshot();
            if (snapshot == null || snapshot.refs().isEmpty()) {
                if (!savedRefs) return;
                // 运行中关闭最后一个 Ref 后，空闲代码库可能已被释放。仍须清除上次保存的 Ref。
                snapshot = new LuaSnapshots.Library(Map.of(), List.of());
            }
            var tag = LuaSaveCodec.encode(snapshot, objects);
            Files.createDirectories(file.getParent());
            IOUtilities.writeNbtCompressed(tag, file);
            savedRefs = !snapshot.refs().isEmpty();
        } catch (IOException | RuntimeException failure) {
            LOGGER.error("客户端 Lua 存档写入失败，保留上次完整存档 {}", file, failure);
        }
    }
}
