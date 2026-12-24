package org.blackhuhu.commandsystem.api.subsystem.html.trigger;

import org.blackhuhu.commandsystem.api.gui_vm.OperationFrame;
import org.blackhuhu.commandsystem.api.subsystem.html.lua.LuaEmbedding;
import org.blackhuhu.commandsystem.api.subsystem.html.render.VirtualNode;

/**
 * 单个虚拟节点的触发入口。每项绑定的计时和条件状态随实际节点独立维护。
 * 只处理当前页面仍然有效的绑定，节点移除或页面关闭后停止提交。
 * 触发时统一调用 {@link LuaEmbedding#call}，不等待 Lua 执行结束。
 */
public interface NodeTriggers {
    /**
     * 只在当前节点的 {@link VirtualNode#getOperations()} 中精确匹配操作键。
     * 命中时将操作帧数据交给该项绑定。提交成功即消费操作，异步失败也不补发组件默认操作。
     *
     * @param frame 当前目标收到的操作帧
     * @return 已提交时为 true，未命中时为 false，允许后续系统方法和组件处理
     */
    boolean triggerOperation(OperationFrame frame);

    /**
     * 检查本节点到期的定时项，向各自的动作传入本次节点数据快照。
     * 同一 tick 重复通知不得重复触发。绘制次数不影响计时。
     *
     * @param tick 页面使用的单调递增逻辑客户端 tick 编号
     */
    void triggerTime(long tick);

    /**
     * 使用当前节点数据快照异步检查条件。首次有效结果建立基线，
     * 之后仅在结果由 false 变为 true 时，才把同一份快照交给动作。
     * 失败或过期的结果不得改变基线或触发动作。
     */
    void triggerConditions();

    /**
     * 从绑定在节点上生效时开始计时。
     *
     * @param delayTicks 首次触发前等待的非负 tick 数，0 表示第一次检查即可触发
     * @param intervalTicks 重复间隔，0 表示只触发一次，正数表示周期触发
     * @param action 到期时调用的嵌入对象
     */
    record Timer(long delayTicks, long intervalTicks, LuaEmbedding action) {}

    /**
     * 一项条件绑定。判断和动作分别持有各自的嵌入对象。
     *
     * @param predicate 判断脚本，首个返回值应为布尔值，缺失或类型错误视为本次判断失败
     * @param action 条件由假变真时调用的脚本
     */
    record Condition(LuaEmbedding predicate, LuaEmbedding action) {}
}
