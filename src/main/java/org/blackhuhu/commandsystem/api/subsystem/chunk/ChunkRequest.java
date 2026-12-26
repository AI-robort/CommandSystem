package org.blackhuhu.commandsystem.api.subsystem.chunk;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.world.level.ChunkPos;
import org.jetbrains.annotations.ApiStatus;

import java.util.Set;

/** 账号内一项可恢复的区块请求。只记录值，票据、连接和区块对象不进入账号快照。 */
@ApiStatus.Internal
public interface ChunkRequest {
    String HANDLE = "chunk_request";

    /** 来源键的唯一性限于当前账号。 */
    String key();
    ResourceLocation dimension();
    Set<ChunkPos> chunks();

    /** 是否主动维持最低等级。未强加载的请求只使用已有区块。 */
    boolean force();
    FullChunkStatus level();

    /** 独立贡献账号视野。同步只对已可见且达到要求的区块生效。 */
    boolean visible();
    boolean sync();
    long version();
}
