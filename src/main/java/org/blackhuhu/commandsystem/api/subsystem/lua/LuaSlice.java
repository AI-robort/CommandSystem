package org.blackhuhu.commandsystem.api.subsystem.lua;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.lua.LuaFunction;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nullable;
import org.squiddev.cobalt.LuaError;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionStage;

/** 仅由框架持有的一次调用现场。可以跨线程续跑，同一时刻只允许一个线程进入。 */
@ApiStatus.Internal
public interface LuaSlice {
    /** 片段只向发起调用的 Ref 查询私有宿主，不持有可修改的函数映射。 */
    interface Hosts {
        boolean hasGroup(String name);
        @Nullable LuaFunction find(String name);
    }

    /**
     * 推进一段执行。budget 为本段允许的正数 VM 检查次数，受保护的共享操作有独立上限。
     * 返回 null 表示本次让出执行权，空列表表示已完成且无返回值。显式 nil 保留原位置。
     * @throws IllegalStateException 重入、宿主尚未返回、现场已结束或核心已关闭
     * @throws CancellationException 本次调用已被取消
     * @throws LuaError Lua 执行失败
     */
    @Nullable List<ValueContainer> resume(int budget) throws LuaError;

    /** 请求本片段在检查点让出执行权，可由其他线程投递。 */
    void interrupt();

    /** 永久撤销本次调用，迟到的回包不能重新激活它。重复取消无副作用。 */
    void cancel();

    /** 是否仍在等待异步宿主的结果。 */
    boolean waiting();

    /** 片段退出后订阅本次等待。结果已就绪或本段无需等待时返回 null，执行器可直接重新排队。 */
    @Nullable CompletionStage<?> suspension();

    /** 进入解释器前按页刷新私有值，并沿用发起调用的 Ref 的实时函数表。重启恢复时没有旧授权。 */
    void refresh(Map<String, DataObject> fields, @Nullable Hosts hosts);

    /** 片段退出后取出本段修改的字段副本，包括表内修改。只由所属 Ref 提交。 */
    Map<String, DataObject> changes();

    /** 是否已在共享访问之前暂停，下一段需要独占共享操作。 */
    boolean transferring();

    /** 是否已正常结束、失败或取消。 */
    boolean finished();
}
