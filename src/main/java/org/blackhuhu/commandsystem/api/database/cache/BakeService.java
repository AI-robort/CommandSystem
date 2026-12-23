package org.blackhuhu.commandsystem.api.database.cache;

import java.util.concurrent.CompletionStage;

/** 每个逻辑端一个实例。通过 submit 直接排队生成，或通过 bake 发起一次本端检查。 */
public interface BakeService extends BakePort {
    /**
     * 在本端独立线程上逐个调用本轮登记的烘焙检查。启动且默认文件就绪后自动调用一次。
     * 返回的阶段在检查及其通过本端口提交的生成函数结束后完成。单项失败不妨碍其余入口，
     * 本轮最终异常完成。取消等待不撤销已经提交的写入，关闭后返回失败的阶段。
     */
    CompletionStage<Void> bake();
}
