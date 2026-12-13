package org.blackhuhu.commandsystem.api.sub_system.html.tree.event;

import org.blackhuhu.commandsystem.api.sub_system.html.file.scope.LuaEventSource;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.page.HtmlLua;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.util.Map;

/**
 * EventMethod —— 方法打包函数（事件统一装载单元）：<b>组件默认方法与 lua 编译函数
 * 统一打包</b>成同一形态，装载进节点的事件表（{@code Map<事件键, EventMethod>}——
 * 后设覆盖前设：lua 声明覆盖组件默认）。
 *
 * <p><b>两个方向、两种形态</b>：
 * <ul>
 *   <li><b>外部 → 事件</b>：具名参数表 {@code Map<String, Object>}。不同事件键带的
 *       数据本来就不同（鼠标点击是 x / y / button，按键按下是 key / char …），
 *       分发器按注册键把参数打包成表后交给 {@link #invoke(Map)}，执行体按字段名
 *       取值，不靠位置猜。</li>
 *   <li><b>事件 → 渲染</b>：只保留<b>字符串</b>。事件内部持有一张
 *       {@code Map<String, String>} 数据表，一个事件可以并存多项数据（如
 *       "text" / "selection"）；执行体写入即推进版本，槽以运行时源读取同一份数据，
 *       渲染函数也可以直接经 {@link #getData(String)} / {@link #stamp()} 取用。
 *       事件不直接改槽，方法也不存进槽——渲染就是渲染，事件就是事件。</li>
 * </ul>
 *
 * <p><b>谁能写</b>：写事件数据的入口只有组件内部逻辑与事件执行体；普通键经 lua
 * 桥接线，api 不向声明层暴露可写句柄。
 *
 * <p><b>空事件</b>：节点与槽不留 null——没有绑定逻辑的位置放空事件（调用直接返回
 * false = 未消费，不改动任何数据；数据项按不存在处理）。分发链按表遍历即可，
 * 不逐项判断"有没有事件"；一个槽没有对应事件时，拿到的就是空事件。
 *
 * <p><b>节点上下文</b>：由分发链提供（命中链已经给出所属 Root 与节点），不通过参数
 * 容器传递。参数表只装本次事件的字段，不装节点、Root 或其他槽的数据；因此事件
 * 执行体没有读取其他槽、其他节点数据的通道。
 *
 * <p>装载内联事件时只绑定所属作用域的调用入口和静态源码对象。触发时由
 * {@link HtmlLua#call(LuaEventSource, Map)} 核对来源并提交帧。
 * 事件执行体不直接调用 Ref，不持有 Lua 闭包，不在点击时重新编译代码。
 */
public interface EventMethod {

    /**
     * 读取本键数据表中的一项，供渲染函数使用（事件执行体写入的内容）。
     *
     * <p>一项一个字符串键，一个事件可并存多项；键由事件键约定（项目内小写）。
     * 与槽的运行时源读到的是同一份数据。只读：不推进版本、不触发重建；
     * 要判断变没变看 {@link #stamp()}，不要靠反复读取比对。
     *
     * <p>键不存在、从未写入或空事件时返回空串，不为 null。
     *
     * @param key 数据项键，不为 null
     * @return 该项的字符串值，不为 null
     */
    String getData(String key);

    /**
     * 本键数据表的版本，不为 null；与 {@link #getData(String)} 是同一份数据的两个面，
     * 渲染方据此判断这一帧要不要重建。
     *
     * <p>版本覆盖整张数据表：任一项被写入都推进，因此它只说"这张表变了"，
     * 不区分是哪一项变的。只读视图，不暴露可推进的戳本体；只回答"同一版吗"
     * （{@code same}），不比较大小。读取不推进版本。取值顺序按"先读戳、再取值"，
     * 避免旧值配新戳。
     *
     * @return 当前数据版本
     */
    Stamp stamp();

    /**
     * 执行：参数表由分发器按注册键打包，只读、调用结束即丢弃，不得保存。
     * 返回 false 表示未消费，true 表示已消费，冒泡据此决定是否继续。
     * 对 Lua 事件，提交成功即可消费，不能在输入或绘制线程等待 Lua 执行结束。
     * 运行结果和错误由调用帧报告，执行失败不会重复分发同一次输入。
     *
     * @param args 本次事件的具名参数表，不为 null；字段随事件键而定
     * @return 本次事件是否已消费
     */
    boolean invoke(Map<String, Object> args);
}
