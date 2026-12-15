package org.blackhuhu.commandsystem.api.database.cache;

import org.blackhuhu.commandsystem.api.database.DataGetter;
import org.blackhuhu.commandsystem.api.database.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.FileModule;
import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.concurrent.CompletionStage;

/**
 * 在 {@link RegisterDatabase} 存储、{@link FileModule} 文件根或其下属模块中声明自动烘焙。
 * 子模块使用父模块的文件根，处理方法在子模块实例上执行。与 {@link DataGetter} 同用时，
 * 直接把接收文件快照的处理方法作为烘焙器。路径模板见 {@link DataGetter#key()}。
 * 数据库自动传入文件快照，命中成品时跳过方法体，仍由来源登记监听并校验绑定和版本。
 * 同一实例的预热和实际读取共用烘焙器。首次就绪后只枚举当前来源已授权的文件，
 * 每个文件仅预热实际读取会命中且启用预热的方法。后续新增或修改的文件按需补烘。
 * 该方法可在后台并发调用。
 *
 * <p>单独使用时，仍接受形如 {@code CompletionStage<Void> prepare(Cache cache)} 的实例方法，方法名不限。
 * 参数为 {@link DatabaseRegistry#cache()}。方法向 {@link Cache#bake} 提交本实例所需的产物，
 * 耗时的计算交给 {@link Cache.Baker}，仅在缓存未命中时执行。返回阶段须覆盖本次全部工作。
 *
 * <p>随所属类按逻辑端和版本选取。扫描只索引胜出类的方法声明，不为烘焙加载或构造存储。
 * 静态方法、参数不符、返回原始 {@link CompletionStage} 或其他结果类型，以及标注烘焙的
 * 普通业务 Getter 均拒绝登记。烘焙函数不对网络公开。
 *
 * <p>新实例构造并首次完成 {@link Module#init} 后，数据库只为这个实例启动一轮烘焙，
 * 在句柄就绪后、锁外通过 {@link ModuleHandle#invoke} 对每个独立预热方法各调用一次，
 * 对启用预热的文件处理方法按匹配文件调度。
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
    /** 文件处理方法是否在来源首次就绪后预热。关闭时仍按需缓存。 */
    boolean preload() default true;

    /** 文件处理方法是否允许在来源提供稳定指纹时复用本地成品。关闭时只缓存于内存。 */
    boolean persistent() default true;

    /** 文件处理算法的正整数版本。改变算法或产物格式时递增。 */
    int version() default 1;

    /**
     * 当前实例的烘焙进度。首次就绪时按标注方法计数，后续按需补烘时按该批产物计数。
     * total 为本轮总数，completed 为已结束的项数，包括命中缓存、跳过和失败的项。
     * 进度只描述完成量，不能代替具体产物的读取结果。
     */
    record Progress(int completed, int total) {}
}
