package org.blackhuhu.commandsystem.api.backend;

import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;

import java.util.concurrent.CompletionStage;

/**
 * 已注册 {@link BackendMethod} 的可选构建能力。与指令共用原模块句柄和版本选择。
 * 此调用属于宿主生命周期，不登记为玩家指令，不通过网络传递 Build 或 Cache 实例。
 * 普通后端只实现 {@link Module} 即可。
 */
public interface BuildModule extends Module {
    /**
     * 本端后端和对应来源均就绪后，由宿主在初始化锁外通过 {@link ModuleHandle#invoke}
     * 发起构建。项目就绪、正式包绑定或相关配置更新时按各自来源调用。
     * 同一来源、绑定和版本的在途调用合并，不因每个键或每次打开界面而重复调用。
     *
     * <p>由后端选择要查询的键，自行取得已授权的文件来源，再选择直接处理或主动持有
     * 文件网根。缺少可选入口可以正常跳过。不同绑定的任务可能并发，实例不得用单一字段
     * 保存所有账号的状态。构建失败、失效、换包和释放时撤回本轮独占的监听与文件持有。
     * 不得阻塞游戏线程、执行玩法脚本或在后台创建渲染实例。
     *
     * @param build 绑定本次逻辑端和来源的只读参数。可多次调用 {@link Build#read(String, String)}
     * @param cache 同一绑定的已有缓存，按需复用 {@link Cache#read} 或 {@link Cache#bake}
     * @return 覆盖本轮异步读取和烘焙的非空阶段。失败时异常完成，不影响其他模块。
     *         过期结果不得发布。宿主持有本模块直到本轮阶段结束
     */
    CompletionStage<Void> build(Build build, Cache cache);
}
