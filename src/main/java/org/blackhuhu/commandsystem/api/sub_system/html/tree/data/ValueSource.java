package org.blackhuhu.commandsystem.api.sub_system.html.tree.data;

import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;

/**
 * 节点的业务值来源。活动来源只在其所属线程读取，不能从渲染线程回调 Lua 或访问世界。
 * 更新帧按实际输入版本取得快照，来源在后台继续变化时登记下一批工作。
 * 内容和版本均未变时，新旧树共用同一份不可变快照。仅消费检查点变化时只更新对应元数据，
 * 保留未变的字符串和绘制负载。持有快照不会延长来源或 Ref 的寿命。
 */
public interface ValueSource {
    /**
     * 固定字符串、有效样式、可选负载、几何与对应的版本戳，整组数据必须一致。
     * 活动来源由所属线程取样，已经冻结的快照可返回自身。
     * @throws IllegalStateException 在无权读取活动来源的线程调用，或来源已经失效
     */
    Snapshot snapshot();

    /**
     * 已脱离可变来源的只读快照。全部可达数据均须不可变，不能捕获活动来源、节点、
     * 界面、Lua 表或世界对象。渲染时允许按需读取，不能重新求值或吸收后续版本。
     */
    interface Snapshot extends ValueSource {}

    /** 本次读取的原始字符串；null 表示来源无值，空字符串表示有值。读取不布局、不推进版本。 */
    String value();

    /**
     * 可选的类型化绘制负载，缺省为 null。负载及其整个对象图须不可变，不能包含
     * LuaTable、Entity、Level、Node 或来源句柄；与 value 共用同一 stamp。
     * 保护读取口必须转发此值，宿主在所属数据线程与字符串一同固定后再交给绘制线程。
     * 绘制方法只能读取本批冻结的负载，不回调数据所属线程或访问世界。
     */
    default Object payload() { return null; }

    /** 节点的有效样式。无对应样式时返回 null，发布后保持该版样式。 */
    default String property(String key) { return null; }

    /** 当前绘制盒的内容窗口，坐标相对本盒 frame 原点；未绑定盒子时为 null。 */
    default RenderArea window() { return null; }

    /** 当前内容画布，坐标相对内容窗口；渲染线程须使用与文字一起冻结的几何快照。 */
    default RenderArea canvas() { return null; }

    /** 当前来源版本，只读、不为 null；不能直接把随生产者变化的视图保存为消费检查点。 */
    Stamp stamp();
}
