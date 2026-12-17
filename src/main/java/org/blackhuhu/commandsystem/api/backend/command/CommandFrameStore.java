package org.blackhuhu.commandsystem.api.backend.command;

import org.blackhuhu.commandsystem.api.database.bridge.DataHandle;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

/**
 * 指令系统管理本端调用帧及其暂存数据的内部契约。仅指令宿主在所属端主线程调用。
 * 帧参数仅在本次操作中使用，按帧标识关联暂存数据。数据库只接收身份证和独立的数据操作，
 * 不接收帧或持有指向帧的回调。只有参与暂存的修改可以回滚，外部操作不受保护。
 */
public interface CommandFrameStore {
    /** 本端最近一次完整发布的只读版本戳，与单个字段的生产戳独立。 */
    Stamp committedStamp();

    /**
     * 为已核验来源和入口的指令帧建立暂存视图。返回的入口仅在该帧活动期间可用，
     * 只能使用原调用者的身份证。没有数据库身份的指令仍可执行，但不能借用其他身份。
     * 一次只处理一个根请求，其子帧继承根的基准版本。串行子帧可见此前已合并的修改，
     * 并行子帧共享分支开始前的只读基线。未修改的隔离值可复用。
     * @throws Exception 无法建立一致的数据视图，释放本次临时状态
     */
    DataHandle.Access open(CommandFrame frame) throws Exception;

    /**
     * 将成功子帧的读写记录、授权依据与候选状态交给直接父帧，子帧进入 MERGED。
     * 不回写、不推进发布戳、不通知监听。并行分支按输入顺序合并。若一支写入另一支
     * 读取或写入的同一目标，终止根请求，禁止后合并者直接覆盖。
     * @throws IllegalStateException 父子关系或状态无效，或发生分支冲突
     */
    void merge(CommandFrame parent, CommandFrame child);

    /**
     * 仅接收本存储已打开、尚未失败、已合并全部成功子帧的 OPEN 根帧。回写前统一复核
     * 各帧原绑定、实际使用过的桥、授权目标及依赖版本。无关目标的更新不使本次提交失败。
     * 校验未通过时不开始回写，保留失败记录供分发器丢弃。最终校验到发布之间禁止交错写入。
     * 通过后进入 COMMITTING，由各存储发布桥已暂存的最终状态。禁止重放原始桥调用。
     * 完整回写成功才发布版本、进入 COMMITTED 并通知监听者。
     * 回写故障置为 FAILED，停止受影响数据的交付，按相反顺序恢复已尝试的目标。
     * 原目标必须包含实际存储范围，恢复不得依赖玩家当前绑定。保留恢复记录，禁止重复提交或发送成功回执。
     *
     * @return 完整发布后的戳。没有待回写项时沿用基准戳
     * @throws SecurityException 回写前原绑定或授权已失效
     * @throws Exception 基准版本冲突或存储故障，分发器按帧状态区分
     */
    Stamp commit(CommandFrame frame) throws Exception;

    /**
     * 丢弃本存储已打开的帧和未启动动作，进入 DISCARDED。子帧丢弃不影响父帧原值，
     * 根帧丢弃覆盖全部已合并修改。保持原版本且不发变更通知。
     * 重复丢弃 DISCARDED 帧无操作，不能丢弃已开始回写的帧。
     * @throws Exception 释放失败，帧进入 FAILED
     */
    void discard(CommandFrame frame) throws Exception;
}
