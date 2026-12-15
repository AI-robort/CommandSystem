package org.blackhuhu.commandsystem.api.database.command;

import org.blackhuhu.commandsystem.api.backend.command.CommandDispatcher;
import org.blackhuhu.commandsystem.api.backend.command.CommandFrame;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

/**
 * 每个逻辑服务端由 Database 提供给 {@link CommandDispatcher} 的帧存储入口。
 * 仅宿主在服务端主线程管理生命周期，不作为文件模块、数据获取方法或脚本入口公开。
 * 存储只对参与帧的暂存数据负责，无法撤销业务自行执行的外部操作。
 */
public interface CommandFrameStore {
    /** 本服务端最近一次完整发布的只读版本戳，与单个字段的生产戳独立。 */
    Stamp committedStamp();

    /**
     * 为已核验来源和入口的指令帧打开数据库视图。由该视图在签发句柄时核对具体访问权限。
     * 一次只处理一个根请求，其子帧继承根的基准版本。串行子帧可见此前已合并的修改，
     * 并行子帧共享分支开始前的只读基线。未修改的隔离值可复用。
     * @throws Exception 无法建立一致的数据视图，释放本次临时状态
     */
    CommandDataFrame open(CommandFrame frame) throws Exception;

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
