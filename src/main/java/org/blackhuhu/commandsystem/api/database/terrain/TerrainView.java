package org.blackhuhu.commandsystem.api.database.terrain;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.module.Module;

import java.util.OptionalInt;

/**
 * 逻辑服务端的内存地形存储。通过 {@link RegisterDatabase} 声明
 * {@code key = TerrainView.KEY, side = Side.SERVER}，保留空的 {@code folder} 和 {@code folders}。
 * 不创建地形目录，不写入账号存档或磁盘缓存，不提供文件来源、跨端读取或客户端实例。
 *
 * <p>在玩家当前绑定的账号库中调用 {@code database.get(TerrainView.KEY, TerrainView.class)}
 * 取得地形存储。每次观察独立保存当前范围和按区块索引的地表数据。
 * 可复用原版高度图，观察不得阻止区块卸载。
 * 观察和地表查询只在服务端主线程执行，范围限于服务端已发给该玩家的区块。
 * 查询本身不等待、生成或强制加载区块。无人机会话单独管理临时加载、发块和实体跟踪，
 * 本存储只观察已获准并实际发出的结果。
 */
public interface TerrainView extends Module {
    String KEY = "terrain";

    /**
     * 为玩家当前连接、世界实例和账号绑定创建独立观察。调用方负责关闭。
     *
     * @param player 服务端从真实连接取得的在线玩家，仅用于核验归属和确定观察世界
     * @return 仅在本次绑定内有效的观察，初始没有成功范围
     * @throws SecurityException 玩家当前绑定的账号与存储所属账号不匹配
     * @throws IllegalStateException 不在服务端主线程，或玩家连接、世界或存储已失效
     */
    Observation observe(ServerPlayer player);

    interface Observation extends AutoCloseable {
        /**
         * 请求以 center 为中心的 3×3 区块。所有区块均在玩家当前跟踪范围内、
         * 已发送且仍加载时才切换并返回 true。否则返回 false，保留上次成功范围。
         * 可在后续 tick 重试，相同请求不重复持有资源。
         *
         * @throws IllegalStateException 观察已失效
         */
        boolean request(ChunkPos center);

        /**
         * 读取上次成功范围内指定方块列的当前地表高度，采用 WORLD_SURFACE 高度图，
         * 返回最上层非空气方块的上一格 Y。越界、空列、区块不再可见或已卸载、观察失效时为空。
         * 查询不扩大观察范围，不触发额外加载。
         */
        OptionalInt surfaceY(int blockX, int blockZ);

        /** 主动关闭、换世界、账号绑定失效、断连或存储释放后为 true，旧观察不能复活。 */
        boolean isClosed();

        /** 只释放本次观察。玩家本体与其他观察仍需的资源保持有效。重复关闭无副作用。 */
        @Override
        void close();
    }
}
