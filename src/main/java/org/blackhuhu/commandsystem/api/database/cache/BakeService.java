package org.blackhuhu.commandsystem.api.database.cache;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

import java.util.concurrent.CompletionStage;
import java.util.function.Function;

/** 本端烘焙后端的提交入口。静态检查和动态函数都走本端系统指令。 */
public interface BakeService extends BakePort {
    /** 按已核验的逻辑文件描述提交普通生成函数。 */
    void submit(DataObject file, BakeFunction generate);

    /** 提交结果函数，取得本次生成的异步结果。取消等待不会撤销写入。 */
    CompletionStage<DataObject> submitAsync(Function<BakePort, DataObject> generate);

    /** 对同一逻辑文件的相同版本合并生成，成功时交付各自的结果副本。 */
    CompletionStage<DataObject> submitAsync(DataObject file, Function<BakePort, DataObject> generate);

    /**
     * 在本端独立线程上逐个调用本轮登记的烘焙检查。启动且默认文件就绪后自动调用一次。
     * 返回的阶段在检查及其通过本端口提交的生成函数结束后完成。单项失败不妨碍其余入口，
     * 本轮最终异常完成。取消等待不撤销已经提交的写入，关闭后返回失败的阶段。
     */
    CompletionStage<Void> bake();
}
