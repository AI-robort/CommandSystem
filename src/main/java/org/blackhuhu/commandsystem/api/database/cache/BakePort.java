package org.blackhuhu.commandsystem.api.database.cache;

/** 烘焙方法确认需要生成文件后使用的提交入口，注册表不创建线程。 */
@FunctionalInterface
public interface BakePort {
    /**
     * 将生成函数加入本端独立线程的队尾，立即返回。函数不应等待本队列的后续工作。
     * @throws java.util.concurrent.RejectedExecutionException 所属管理器已停止接收工作
     */
    void submit(BakeFunction generate);
}
