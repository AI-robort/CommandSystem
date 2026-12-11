package org.blackhuhu.commandsystem.api.module;

import org.blackhuhu.commandsystem.api.DataObject;

import java.util.Optional;

/**
 * 顶层模块与子模块共用的生命周期和直属子模块查询接口。
 * 各模块定义下属注册表和业务入口。自动注册处理器按声明将注册项分配到对应逻辑端的表，
 * 模块从本端已装配的注册表中选择需要初始化的子项。
 *
 * <p>查询只在当前模块所属的逻辑端和运行时内进行。键是直属子模块的注册键，
 * 不解析为多级路径、指令键或数据获取键。无子模块时，合法查询一律未命中。
 * 主接口和所有附加接口必须由同一注册类实现，继承的接口也参与匹配。
 *
 * <p>查询参数均不得为 null，键不得为空白，类型参数必须是接口。
 * 传入 null 抛出 {@link NullPointerException}，空白键或非接口类型抛出
 * {@link IllegalArgumentException}。
 */
public interface Module {
    /**
     * 由 {@link ModuleHandle} 在无参构造完成后、缓存实例前同步调用一次。
     * 上级通过 {@link ModuleHandle#init(DataObject)} 更新数据时，已加载的实例会再次收到调用。
     * 预热、直接查询与桥接调用命中缓存时不会重复初始化。
     * 初始化期间不得直接或间接请求尚在初始化的自身实例。
     * 数据字段由当前模块与上级约定，无需传入逻辑端、注册键、来源或路径。
     * 当前模块根据自己的注册表决定初始化哪些子项，可为各子项分别准备数据。
     * 延迟加载的子项在首次使用时取得相应数据。释放后重建时，模块自行按需恢复存档。
     * 首次初始化失败的实例不得对外发布，后续重试必须构造新实例。
     * 在线刷新可能与已在执行的业务并行，模块应先校验新数据，再安全替换状态，失败时保持可用。
     *
     * @param data 上级提供的初始化数据快照，无需额外数据时传入空快照
     */
    void init(DataObject data);

    /**
     * 检查版本选择后保留的注册类，无需构造或初始化子模块，也不发起跨端请求。
     * 返回值只反映接口匹配情况，不表示实例已就绪或调用方已获授权。
     *
     * @param key 直属子模块的注册键
     * @param type 必须实现的主接口
     * @param required 还须同时实现的其他接口，可省略
     * @return 键存在且全部接口匹配时为 true
     */
    boolean has(String key, Class<?> type, Class<?>... required);

    /**
     * 按与 {@link #has} 相同的条件查找子模块，匹配后才通过 {@link ModuleHandle#get()} 取得实例。
     * 两次释放之间，同一条目的预热、并发首次访问和桥接调用共享同一个成功初始化的实例。
     * 实例释放后应重新查询，调用方不得继续使用旧实例。
     * 附加接口只用于筛选，返回类型由主接口决定。
     *
     * @param key 直属子模块的注册键
     * @param type 返回实例的主接口
     * @param required 还须同时实现的其他接口，可省略
     * @param <T> 主接口类型
     * @return 已初始化的实例。键不存在或任一接口不匹配时返回 {@link Optional#empty()}
     * @throws IllegalStateException 子模块构造或初始化失败，异常应保留模块键和原始原因
     */
    <T> Optional<T> get(String key, Class<T> type, Class<?>... required);

    /**
     * 当前模块在释放前自行保存数据，保存内容、位置和格式由本模块决定。
     * 保存完成后返回，无需保存时直接返回。此方法不销毁实例。
     *
     * @throws IllegalStateException 保存失败，原实例仍可使用
     */
    void saveOnRelease();

    /**
     * 尝试释放指定直属子模块的空闲实例。所属模块决定空闲期限和可释放的条目。
     * 检查时不得触发懒加载。执行中、挂起中或仍被占用的实例不能释放。
     * 释放期间协调同一键的新调用，防止它们取得即将失效的实例。
     *
     * <p>调用子项的 {@link #saveOnRelease()}，仅在正常返回后清除实例缓存。
     * 保留注册声明、模块句柄与桥接入口，下次使用时重新构造并初始化。
     *
     * @param key 直属子模块的注册键
     * @return 实际释放时为 true。键不存在、尚未加载或当前不能释放时为 false
     * @throws IllegalStateException 子模块保存失败，保留原实例和异常原因
     */
    boolean release(String key);
}
