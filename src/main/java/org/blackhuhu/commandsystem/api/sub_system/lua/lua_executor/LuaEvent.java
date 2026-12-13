package org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor;

/**
 * LuaEvent —— 一次唤醒投递（执行器的事件记录）。
 *
 * <p>执行器内部按<b>键</b>定位等待者（键 → 等待帧），本记录是投递侧的形态：
 * 键决定唤醒谁，快照是要交给脚本的数据，序号用于诊断与排序。
 *
 * <p><b>键的唯一性才是防迟到的机制：</b>
 * <ul>
 *   <li><b>请求类</b>等待（定时、RPC 回包、主线程任务）的键由登记方生成且
 *       <b>全局唯一</b>（如 {@code __timer__17}、{@code __rpc__42}、
 *       {@code __task__8}）——上一轮的迟到事件唤醒的是旧键，而帧早已不在那张
 *       等待表上，天然丢弃，不需要任何比对。</li>
 *   <li><b>外部事件类</b>（如 {@code player_join}）用约定名，按"表里仍有登记"
 *       投递。若业务需要区分"事件的发生时刻早于等待的登记时刻"，须由事件源
 *       自带时间戳另行判定；{@link #seq} 不承担该职责。</li>
 * </ul>
 *
 * @param key      等待键（非空白；与帧挂起时登记的键一致）
 * @param snapshot 数据快照（Java 值；必须脱离 Lua 对象——跨线程投递前不得携带活的
 *                 {@code LuaTable}）
 * @param seq      投递序号（诊断 / 排序用）
 */
public record LuaEvent(String key, Object snapshot, long seq) {

    /** 紧凑构造器：键为定位依据，不允许空白。 */
    public LuaEvent {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("事件键不能为空白");
        }
    }

    /** 无数据投递（快照为 null）。 */
    public static LuaEvent of(String key, long seq) {
        return new LuaEvent(key, null, seq);
    }
}
