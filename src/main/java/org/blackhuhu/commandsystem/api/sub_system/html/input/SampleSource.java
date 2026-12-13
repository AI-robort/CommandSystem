package org.blackhuhu.commandsystem.api.sub_system.html.input;

import java.util.Map;

/**
 * 在物理按下时采集目标数据。同一次操作的短按延迟确认和拖动均沿用按下时的快照。
 * 返回值不保留画笔、活动实体或可变 Lua 表。
 */
public interface SampleSource {
    Map<String, Object> captureInput(String actionKey, String triggerKey, double x, double y);

    /** 从按下帧取得触发键和起始位置。 */
    Map<String, Object> captureInput(String actionKey, GuiInputFrame press);

    /** 判断两次采样能否作为同一目标的连续输入处理。 */
    boolean sameInputTarget(String action, Map<String, Object> first, Map<String, Object> next);
}
