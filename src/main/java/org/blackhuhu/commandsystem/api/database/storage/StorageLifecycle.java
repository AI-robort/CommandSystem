package org.blackhuhu.commandsystem.api.database.storage;

import org.blackhuhu.commandsystem.api.database.table.DataNode;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** 常驻任务的启动和协作停止。没有运行任务的模块可以沿用默认实现。 */
public interface StorageLifecycle {
    /**
     * 世界启动时，{@link StartupPlan} 指定的存储全部完成初始化后，由逻辑服务端主线程调用一次。
     * 可在这里使用已就绪的存储并启动持久任务。长任务应交给所属模块调度。
     * 普通按需加载、手动更新和玩家登录均不会触发此回调。
     */
    default void start(DataNode node) {}

    /**
     * 在独立的虚拟线程通知本节点的任务停止，其他账号共享的实例仍然有效。需要操作游戏世界时，向对应主线程投递任务。
     * 应立即返回，任务停稳且已提交最终节点快照时完成。同批存储共用五秒期限，
     * 逾期的节点放弃本次未保存的变更，保留原有存档和配置文件。
     * 可能与已经受理的桥并发，也可能在本节点未曾调用 start 时发生。不要等待数据库关闭，
     * 不要在此申请新桥，已受理的短期操作由数据库另外等待。普通存档不调用此方法。
     */
    default CompletionStage<Void> stop(DataNode node) {
        return CompletableFuture.completedFuture(null);
    }
}
