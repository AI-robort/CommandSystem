package org.blackhuhu.commandsystem.api.subsystem.chunk;

import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.world.level.chunk.LevelChunk;
import org.jetbrains.annotations.ApiStatus;

/** 本端世界中一个实际可用的区块。仅限对应游戏线程使用，不向句柄、Lua 或存档交付。 */
@ApiStatus.Internal
public interface ChunkInfo {
    String HANDLE = "terrain";

    LevelChunk chunk();
    FullChunkStatus level();

    /** 区块替换或数据更新后发生变化，只在本端当前世界内比较。 */
    long revision();
}
