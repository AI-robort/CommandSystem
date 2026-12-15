package org.blackhuhu.commandsystem.api.sub_system.lua.lua_system_variable;

import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_notification.NotificationToken;

import java.util.function.Consumer;

/**
 * 一个系统变量的已发布快照来源，供各个私有 Lua 业务状态按需订阅。
 *
 * <p>每次发布独立的 DataValue，发布后不再修改其内容。无值使用 {@link DataValue#isNull()} 为真的显式空值，不传 Java null。
 * 来源负责世界线程读取、权限检查及必要的网络同步，不向 Lua 暴露世界活对象。
 * subscribe 和返回 token 的 get 须允许 Lua 线程调用；get 读取最新已发布快照，
 * 不同步等待 Minecraft 线程。来源回调可以来自其他线程，接收方仅安排 Lua 更新任务。
 *
 * <p>通知表示需要重新取数，允许合并中间状态。消费者先登记，再用 token.get 首次同步；
 * 后续任务也重新 get，不把迟到的通知参数写回旧值。来源弱持有 token，
 * 业务状态强持有 token；解绑或关闭后接收方立即失效，迟到任务不得修改已退休状态。
 */
@FunctionalInterface
public interface LuaSystemVariableSource {
    /** 仅登记、不立即通知；返回的 token 可在首次通知之前读取当前快照。 */
    NotificationToken<DataValue> subscribe(Consumer<? super DataValue> listener);

    /**
     * 按实例及编译前解析出的具体路径订阅，例如 item 或 camera.position。
     * 同一 Ref 的节点可共享物品目录；不同实例的目录相互隔离。
     * 在所属 Lua 线程调用，owner 的私有值树已建立；不得同步等待世界线程。
     * 不需要实例归属的来源沿用普通订阅。
     */
    default NotificationToken<DataValue> subscribe(LuaRef owner, String path, Consumer<? super DataValue> listener) {
        return subscribe(listener);
    }

    /**
     * 显式释放本来源返回的 token。解绑、候选准备失败及实例销毁均配对调用，须幂等且不抛异常。
     * 可由生命周期清理线程调用；不得读取 Lua 对象，世界或网络清理由来源异步安排。
     * 仅使用弱 token 的普通来源无需额外清理。
     */
    default void release(NotificationToken<DataValue> token) { }
}
