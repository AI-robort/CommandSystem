package org.blackhuhu.commandsystem.api.database.control_pack;

import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker;
import org.blackhuhu.commandsystem.api.database.control_pack.render.RegisterControlPackRender;
import org.blackhuhu.commandsystem.api.util.version.Version;

import java.util.function.Supplier;

/**
 * 控制包数据库的内容注册表。每个逻辑运行时一份，所有账号共享本端声明。
 * 注册桥在装配期串行登记，账号切换、选择控制包和重载文件均不重复登记。
 * 业务方通过 {@link ControlPackData} 读取，不能借读取参数登记或替换方法。
 *
 * <p>注册桥在每个目标端按各自的键以 Maven 规则比较 {@link Version}。高版本胜出，
 * 同版本冲突记录错误并保留先到项。COMMON 与端专属的业务声明按同一规则参与选版。
 * 业务烘焙、服务端外观生成、客户端外观读取分别选版，互不覆盖。
 * 烘焙缓存按逻辑端、包来源和登记项隔离。复用前需核对提供模组、实现版本和实际输入，
 * 渲染成品还须核对格式与条目名。不同类型的同名条目不能合并为同一个任务。
 *
 * <p>登记和冻结均不构造烘焙器或读取器，不访问文件。每个工厂在首次使用时构造非空实例，
 * 本端同一登记项并发共享该实例。构造失败不缓存，可在下次任务中重试。
 * 登记参数或声明字段为 null 时抛出 {@link NullPointerException}，键、类型、实现版本或
 * 来源模组为空白，格式版本非正或登记键重复时抛出 {@link IllegalArgumentException}。
 * {@link #freeze()} 后再次登记抛出 {@link IllegalStateException}。
 */
public interface ControlPackRegistry {
    /** 胜出业务声明。key 来自 {@link RegisterControlPackMethod#key()}，provider 是来源模组 ID。 */
    record MethodInfo(String key, String implementationVersion, String provider) {}

    /** 胜出渲染声明。format 来自 {@link RegisterControlPackRender}，实现版本和来源取自同一个类。 */
    record RenderInfo(ControlPackRenderBaker.Format format, String implementationVersion, String provider) {}

    /**
     * 按内容键登记本端烘焙方法。所有控制包复用同一声明，各包独立跟踪输入和结果。
     *
     * @param info 注册桥选出的业务声明
     * @param factory 该内容的烘焙器构造入口
     */
    void registerMethod(MethodInfo info, Supplier<? extends ControlPackBaker> factory);

    /**
     * 在服务端按资源类型登记当前生成器。新任务使用声明中的格式，旧成品保留自己的格式。
     *
     * @param info 服务端生成器声明
     * @param factory 该类型的生成器构造入口
     * @throws IllegalArgumentException 在客户端登记或同类型已有其他格式的生成器
     */
    void registerRenderBaker(RenderInfo info, Supplier<? extends ControlPackRenderBaker> factory);

    /**
     * 在客户端按资源类型和格式版本登记读取器。收到未知格式时不尝试其他版本，
     * 不按网络提供的类名加载代码。消费方只接收符合自身结果类型及成品引用的对象。
     *
     * @param info 客户端读取器声明
     * @param factory 该格式的读取器构造入口
     * @throws IllegalArgumentException 在服务端登记
     */
    void registerRenderReader(RenderInfo info, Supplier<? extends ControlPackRenderBaker.Reader<?>> factory);

    /** 发布本端只读索引，随后才允许调度烘焙和装载。重复冻结无副作用。 */
    void freeze();
}
