package org.blackhuhu.commandsystem.api.database.cache;

import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.concurrent.CompletionStage;

/**
 * 标记 {@link RegisterDatabase} 存储实例就绪后自动调用的烘焙方法。
 * 仅接受形如 {@code CompletionStage<Void> prepare(Cache cache)} 的实例方法，方法名不限。
 * 参数为 {@link DatabaseRegistry#cache()}。方法向 {@link Cache#bake} 提交本实例所需的产物，
 * 耗时的计算交给 {@link Cache.Baker}，仅在缓存未命中时执行。返回阶段须覆盖本次全部工作。
 *
 * <p>随所属类按逻辑端和版本选取。扫描只索引胜出类的方法声明，不为烘焙加载或构造存储。
 * 静态方法、参数不符、返回原始 {@link CompletionStage} 或其他结果类型，以及同时标注
 * {@link DataGetter} 的方法均拒绝登记。烘焙函数不对网络公开。
 *
 * <p>新实例构造并首次完成 {@link Module#init} 后，数据库只为这个实例启动一轮烘焙，
 * 在句柄就绪后、锁外通过 {@link ModuleHandle#invoke} 对每个标注方法各调用一次。
 * 并发首次访问共用同一轮。构造或首次初始化失败不触发。重复访问、原实例重新初始化
 * 不重复触发。释放后重建的实例重新触发，仍优先使用已有成品。
 *
 * <p>各方法独立调度，不依赖执行顺序。调度时不阻塞调用线程。
 * 进行中的方法持有当前实例，普通读取只需等待自己依赖的产物。
 * 单项失败记录所属键、方法和原因，不阻止其余方法执行。后续读取可按需重试失败项。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Bake {
    /**
     * 当前实例的烘焙进度。首次就绪时按标注方法计数，后续按需补烘时按该批产物计数。
     * total 为本轮总数，completed 为已结束的项数，包括命中缓存、跳过和失败的项。
     * 进度只描述完成量，不能代替具体产物的读取结果。
     */
    record Progress(int completed, int total) {}
}
