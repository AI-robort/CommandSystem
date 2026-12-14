package org.blackhuhu.commandsystem.api.gui_vm.input;

import org.blackhuhu.commandsystem.api.gui_vm.GuiVM;

import java.util.Map;
import java.util.SequencedMap;
import java.util.Set;

/**
 * {@link GuiVM} 在客户端主线程对一次键盘或鼠标输入采样得到的只读数据。
 * 按下时固定候选，接收层根据目标和手势选择实际行为。所有集合及嵌套数据都不可变。
 * 输入不读文件、不发网络请求，也不持有世界、屏幕、组件或脚本对象。
 */
public interface GuiKeyInput {
    /** PRESS 和 RELEASE 均可来自键盘或鼠标。TICK 推进手势计时，CANCEL 清空该层所有进行中的操作。 */
    enum Type { PRESS, REPEAT, RELEASE, MOVE, DRAG, TICK, CANCEL }

    /**
     * 已解析的一条行为绑定。行为键由 {@link #candidates()} 的映射键提供。
     * @param triggerKey 规范化触发键或修饰键合称
     * @param gesture 与文件一致的小写手势名，限 press、release、short、long、double、drag
     * @param conditions 其余键必须保持的状态，true 表示 down，false 表示 up
     */
    record Binding(String triggerKey, String gesture, Map<String, Boolean> conditions) {}

    Type type();

    /** 当前实际物理键，如 key.keyboard.g 或 key.mouse.left。MOVE、TICK 和 CANCEL 为空串。 */
    String key();

    /** 本次采样的单调时钟读数，单位为纳秒。手势按采样时间判定。 */
    long timeNanos();

    /** 当前指针在 GUI 逻辑像素中的横坐标。 */
    double x();

    /** 当前指针在 GUI 逻辑像素中的纵坐标。 */
    double y();

    /** 本次变化生效后的物理键集合。左右修饰键分别记录，松开时已移除本键。 */
    Set<String> downKeys();

    /** 查询本次快照。与配置使用同一套别名规则，例如 Shift 接受任意一侧 Shift。 */
    boolean isDown(String key);

    /**
     * 首次按下时匹配触发键和修饰条件的所有行为，按 JSON 顶层声明顺序排列。
     * 同一操作的 REPEAT、DRAG 和 RELEASE 沿用原候选，不因后来补按修饰键增加候选。
     * MOVE、TICK 和 CANCEL 本身没有候选。持续条件是否还满足由接收层逐次复核。
     */
    SequencedMap<String, Binding> candidates();

    /** 判断整个表中是否显式声明了该行为。即使本次候选为空也可用来屏蔽旧默认触发方式。 */
    boolean isBound(String actionKey);

    /** 原始具名参数。键盘保留 key、scanCode、modifiers，鼠标保留 x、y、button 及适用的拖动增量。 */
    Map<String, Object> arguments();
}
