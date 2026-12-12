package org.blackhuhu.commandsystem.api.database.construction;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.phys.AABB;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.module.Module;

import java.util.List;
import java.util.UUID;

/**
 * 客户端只读施工视图。服务端确认工地后按观察者的账号、友方关系和可见范围投影。
 * 鼠标移动时的私人试摆不进入这里。确认后发布占地。
 * 工地的撤销、完工、失去可见性均撤下对应条目。进入视野及重连时补齐仍有效的工地。
 * 断连或切号时清空旧视图。
 */
public interface ConstructionView extends Module {
    /** 客户端本地数据库模块键。 */
    String KEY = "construction";

    /**
     * 取得当前世界中获准显示的工地，只读已发布状态。单帧绘制期间保留同一份不可变快照。
     *
     * @param dirty 可空弱监听。工地增删、占地改变后置脏，由调用方置净
     * @return 不含其他维度、已撤销或未获准工地的只读列表，无世界时为空
     */
    List<Site> visible(DirtyMarkTransfer dirty);

    /** 同一施工订单的不可变快照。服务端按连接和工地递增版本，撤销也参与判新。 */
    interface Site {
        UUID jobId();
        long revision();
        ResourceKey<Level> dimension();

        /** 旋转后模板局部原点对应的世界方块位置。禁止返回可变坐标对象。 */
        BlockPos origin();
        Rotation rotation();

        /**
         * 服务端按实际放置规则计算的非空世界坐标范围，已经应用朝向。
         * 渲染方可以立即标注这些区域，不能用模型外接盒替代，也不重复旋转。
         */
        List<AABB> occupied();
    }
}
