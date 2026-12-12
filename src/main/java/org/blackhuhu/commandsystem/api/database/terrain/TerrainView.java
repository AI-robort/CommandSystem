package org.blackhuhu.commandsystem.api.database.terrain;

import net.minecraft.world.level.ChunkPos;
import org.blackhuhu.commandsystem.api.module.Module;

import java.util.OptionalInt;

/**
 * 客户端地形数据库方法。按 {@code database.get(TerrainView.KEY, TerrainView.class)}
 * 取得当前客户端的入口。观察者只提交观察范围、读取就绪状态和地表数据。
 * 区块来源、装载和释放由数据库协调，不向调用方交付可变区块或世界实例。
 *
 * <p>所有方法限客户端主线程，均不等待区块到达。首版使用服务端已向当前玩家
 * 下发的原版地形。申请观察不会自行扩大服务端发块、模拟或实体可见范围。
 */
public interface TerrainView extends Module {
    String KEY = "terrain";

    /**
     * 为当前连接、世界实例和账号创建独立观察。调用方负责关闭，多个观察可共享地形。
     *
     * @throws IllegalStateException 当前没有可用世界或账号绑定
     */
    Observation observe();

    interface Observation extends AutoCloseable {
        /**
         * 请求以 center 为中心、包含相邻八个区块的地形。可在后续 tick 重试，
         * 相同请求不重复持有资源。只有整片真实区块已就绪才切换并返回 true。
         * 未就绪时保留上次成功范围。不得以占位空区块充当已加载地形。
         *
         * @throws IllegalStateException 观察已失效
         */
        boolean request(ChunkPos center);

        /**
         * 读取当前成功范围内给定世界方块列的地表高度，采用 WORLD_SURFACE 高度图，
         * 返回最上层非空气方块的上一格 Y。越界、空列、区块已卸载或观察失效时为空。
         * 查询不扩大观察范围，不触发额外加载。
         */
        OptionalInt surfaceY(int blockX, int blockZ);

        /** 主动关闭、换世界、账号绑定失效或断连后为 true，旧观察不能复活。 */
        boolean isClosed();

        /** 只释放本次观察。玩家本体与其他观察仍需的资源保持有效。重复关闭无副作用。 */
        @Override
        void close();
    }
}
