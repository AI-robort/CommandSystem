package org.blackhuhu.commandsystem.api.sub_system.html.input;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.event.EventMethod;

import java.util.Map;
import java.util.Set;

/**
 * {@link GuiActionHandler} 每次投递的唯一入参。同一手势的快照共用操作 ID。
 * 触发键按下时记住起点和按键集合。每次投递的按键状态、时间与坐标固定在本次采样时刻，
 * 先前取得的快照可在松键后或延迟确认时继续读取。
 * 坐标和位移采用 GuiVM 的逻辑像素，向右、向下为正。
 */
public interface GuiInputFrame {
    /** 本 GuiVM 内唯一的操作 ID。 */
    long id();

    /** 节点挑选行为时为空串。调用处理函数时为该函数的行为键，例如 {@code command_system:html.onclick}。 */
    String actionKey();

    /**
     * 在触发键按下时，按控制包声明顺序记录物理键与修饰条件匹配的所有行为键。
     * 包括接收节点没有实现的行为以及尚待确认的短按、长按或拖动。
     * 同一操作的悬停、焦点和后续手势帧都保留这组只读候选。旧帧实现默认公开自己的行为键。
     */
    Set<String> candidateActionKeys();

    /** JSON 中承担触发职责的键所产生的手势。 */
    Gesture gesture();

    /** 本次投递在该手势中的阶段。 */
    Phase phase();

    /**
     * 行为首次成立时为 true。持续行为在 BEGIN 成立，一次性行为在其唯一的 END 投递时成立。
     * 节点刚收到候选、尚未挑选行为时为 false。鼠标带着已成立的手势移入新节点时，
     * 新接收者获得同一操作 ID 的 BEGIN，此时也为 false。
     * 例如打开详情的方法可用此值保证只打开一次，即使包作者把短按改绑为按下。
     */
    boolean isActivation();

    /** 触发手势的物理键，使用 Minecraft 键名，例如 {@code key.mouse.left}。 */
    String triggerKey();

    /** 触发键最初按下后，处于按下状态的所有物理键。双击取第一击，键名格式同 {@link #triggerKey()}。 */
    Set<String> startDownKeys();

    /** 本次采样时处于按下状态的所有物理键。两个键集合都只读，左右修饰键分别记录。 */
    Set<String> downKeys();

    /** 读取快照中的按下状态，键名与 JSON 共用解析规则。{@code Shift} 接受任意一侧 Shift。 */
    boolean isDown(String key);

    /** 距触发键最初按下的单调时间差，单位为纳秒。双击从第一击开始计时。 */
    long elapsedNanos();

    /** 触发键最初按下时的指针横坐标。 */
    double startX();

    /** 触发键最初按下时的指针纵坐标。 */
    double startY();

    /** 当前采样的指针横坐标。 */
    double x();

    /** 当前采样的指针纵坐标。 */
    double y();

    /** 横向位移。首次投递以起点为基准，后续以上次投递的位置为基准。移入新节点的首次 BEGIN 和 CANCEL 的位移为零。 */
    double deltaX();

    /** 纵向位移，计算规则与 {@link #deltaX()} 相同。 */
    double deltaY();

    /**
     * 接收方约定的具名参数，如点击的 x、y、button。返回非 null 的只读表，无字段时为空表。
     * 值为可传给 Lua 的标量、表或列表，嵌套数据同样按值取快照。HTML 适配器可直接将此表交给
     * {@link EventMethod#invoke(Map)}。按键绑定的点击或拖动还提供 input 字段，其中的帧数据表
     * 可由 Lua 事件的第一个变参读取。其中 {@code input.candidateActionKeys} 是按声明顺序排列的候选名称列表。
     */
    Map<String, Object> arguments();

    /**
     * PRESS、LONG、DRAG 分别在按下、达到长按时间、越过拖动阈值时开始持续投递。
     * RELEASE、SHORT、DOUBLE 在松开、确认短按、确认双击时各投递一次 END。
     * JSON 使用对应的小写名称。down、up 是其他键的状态条件。
     */
    enum Gesture { PRESS, RELEASE, SHORT, LONG, DOUBLE, DRAG }

    /** 接受 BEGIN 后，在 GUI 输入更新周期中收到零到多次 UPDATE，最后恰好收到一次 END 或 CANCEL。 */
    enum Phase {
        /** 当前节点接手持续手势，可以建立拖框等临时状态。通过 {@link GuiInputFrame#isActivation()} 区分本次首次成立与跨节点续接。 */
        BEGIN,
        /** 手势仍在进行，接收者可读取当前状态和位移。 */
        UPDATE,
        /** 正常结束，可以提交结果。松开触发键时的快照已反映它的松开状态。 */
        END,
        /** 鼠标手势移交、组合条件提前失效、窗口失焦或来源即将释放，原接收者在此收回临时状态。 */
        CANCEL
    }
}
