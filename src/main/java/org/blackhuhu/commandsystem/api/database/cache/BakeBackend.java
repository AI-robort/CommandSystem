package org.blackhuhu.commandsystem.api.database.cache;

import org.blackhuhu.commandsystem.api.backend.CommandFrame;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.CommandFunction;
import org.jetbrains.annotations.ApiStatus;

import java.util.concurrent.CompletionStage;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Function;

/**
 * 每个逻辑端独立的烘焙后端。无参 {@link #KEY} 负责整轮扫描，{@link #COMMAND_TEMPLATE} 负责一个或多个指定入口。
 * 后端从本端数据库已登记的烘焙方法取得生成函数，检查来源与成品后决定复用、合并或入队。
 * 普通和异步提交共用本端队列，函数可以继续提交工作，但不能在烘焙线程等待后续工作。
 */
@ApiStatus.Internal
public interface BakeBackend extends BackendMethod, BakePort, CommandFunction {
    /** 后端模块键。 */
    String KEY = "bake";

    /** 具体后端类用此模板分别登记客户端和服务端的本端指令。 */
    String COMMAND_TEMPLATE = KEY + " {file}";

    /**
     * 文件变化和动态生成共用的定向指令入口。
     * {@code input.file} 是文件描述，{@code request} 接受逻辑文件引用或非空的引用列表。
     * 列表形式只传 {@code request}。整批校验后合并重复入口，等待所有入口结束再返回。
     * 指令只匹配已登记的烘焙入口，不下载输入文件，不传 Java 函数、账号或任意磁盘写入路径。
     *
     * @param frame 本次指令帧，沿用原调用身份校验文件访问权限
     * @param input 指令模板绑定后的参数
     * @return 复用或生成完成后的结果，业务失败时携带 {@code errorCode}
     */
    @Override
    CompletionStage<DataObject> function(CommandFrame frame, DataObject input);

    /**
     * 直接提交普通函数，使用函数自身的文件描述。受理后立即返回，执行失败由后端记录。
     *
     * @param generate 接收本端烘焙端口的生成函数
     * @throws RejectedExecutionException 本端已停止接收工作
     */
    @Override
    void submit(BakeFunction generate);

    /**
     * 在本端将指令的文件描述与普通函数一起提交，支持直接传入 Lambda。
     * 后端按本次授权解析目标及依赖，函数声明的目标须与解析结果一致。
     *
     * @param file 已核验的 {@code input.file} 描述
     * @param generate 需要生成时执行的函数
     * @throws RejectedExecutionException 本端已停止接收工作
     */
    void submit(DataObject file, BakeFunction generate);

    /**
     * 提交需要返回结果的生成函数，立即取得本次调用的完成阶段。
     * 生成函数在烘焙线程上返回非空结果，不等待它另外提交的函数。
     * 取消等待不会撤销已受理的写入。
     *
     * @param generate 接收本端烘焙端口并返回烘焙结果的函数
     * @return 函数返回时交付其结果，函数抛出异常或返回 null 时异常完成。
     *         本端停止接收工作后，以 {@link RejectedExecutionException} 异常完成。
     */
    CompletionStage<DataObject> submitAsync(Function<BakePort, DataObject> generate);

    /**
     * 在本端将同一份文件描述与结果函数一起提交。有效成品直接复用，同一版本的在途生成共用结果。
     * 取消单次等待不影响其他等待者。执行失败和停止接收工作时的约定同 {@link #submitAsync(Function)}。
     *
     * @param file 已核验的 {@code input.file} 描述
     * @param generate 需要生成时执行的函数，接收本端烘焙端口
     * @return 已有成品或本次生成的异步结果
     */
    CompletionStage<DataObject> submitAsync(DataObject file, Function<BakePort, DataObject> generate);
}
