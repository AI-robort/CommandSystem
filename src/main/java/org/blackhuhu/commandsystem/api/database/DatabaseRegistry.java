package org.blackhuhu.commandsystem.api.database;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.bridge.DataHandle;
import org.blackhuhu.commandsystem.api.database.bridge.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.database.identity.DatabaseIdentity;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;

import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/**
 * 客户端和服务端账号共用的存储注册表。注册桥按逻辑端向主表登记一次存储类和读取入口。
 * 客户端使用一份本地表。服务端各账号共享主表的声明，独立持有已访问的模块句柄。
 *
 * <p>数据库读取键统一写作 {@code 前缀:内部键}，区分大小写。以第一个冒号为界，
 * 两段都不得为空白。前缀匹配 {@link RegisterDatabase#key()}，内部键按 {@link DataGetter#key()}
 * 完整匹配。例如 {@code read("role:health", args, dirty)} 返回角色的业务快照。
 * {@link Module#has}、{@link Module#get} 和 {@link Module#release} 只查询本级直属注册键。
 * 同一存储的读取、烘焙和直接访问共用当前授权范围内的同一个句柄。
 *
 * <p>注册桥按 {@link DataGetter} 的方法签名选择普通或带监听的同步、异步入口。
 * 四种登记共用所属存储的查询树，手工登记也接受完整路径模板。不同存储允许同名内部键。
 * 键格式非法、模板终点重复、所属存储未登记或签名、归属端不合法时，
 * 拒绝登记并抛出 {@link IllegalArgumentException}。
 * 主表只保存未绑定的读取函数，不得捕获存储实例。
 * 客户端按校验通过的 COMMON 声明生成同模板、同监听能力的请求桩，
 * 只传具体键和原始业务参数。服务端按完整路径匹配后检查公开范围，再绑定路径参数。
 * 不要求客户端登记对应的本地存储。
 *
 * <p>初始化时更新已有业务句柄。登记、初始化、查询进度和取得缓存均不会为烘焙创建存储。
 * 存储实例首次初始化成功后才触发一轮 {@link Bake}。并发首次访问共用同一实例和同一轮烘焙。
 * 首次访问通过权限和类型检查后，按注册键原子取得或
 * 创建句柄，新句柄先接收最近一次成功的初始化快照。检查和释放不补建存储，
 * 释放未加载的实例返回 false。进行中的异步调用持有句柄直至实际工作结束。
 */
public interface DatabaseRegistry extends Module, DataHandle.Access {
    /**
     * 取得当前玩家绑定或客户端本地会话的身份证，不接受调用方指定的 UUID。
     * 仅签发本入口已有范围内的身份，不创建存储。服务端主表及按 UUID 查询的管理入口
     * 不能代玩家领证。申请句柄时使用 {@code open(identity, key, request)}。
     *
     * @throws SecurityException 缺少可信来源或原绑定已失效
     * @throws IllegalStateException 数据库已关闭
     */
    DatabaseIdentity identity();

    /**
     * 业务句柄注册扩展。宿主统一收集方法，向调用者只提供 {@link DataHandle.Access}。
     * {@link DataHandle.Access#open} 只返回句柄。烘焙和快照接口保持独立，
     * 不得用 read 调用句柄入口，也不得用 open 直接取得存储实例。
     */
    interface WithHandles extends DatabaseRegistry {
        /**
         * 按完整键登记未绑定的句柄签发方法。与 {@link RegisterDataHandle} 共用键表，
         * 登记不创建模块或句柄。调用时由数据库核验身份证，确定本端存储范围。
         * 不因登记而向远端发布访问权。
         *
         * @param key 存储键和签发方法键组成的完整键
         * @param factory 未绑定实例方法
         * @param <T> 已注册的存储类型
         * @throws IllegalArgumentException 所属存储未登记、签名无效、键非法或重复
         */
        <T extends Module> void registerDataHandle(String key, RegisterDataHandle.Factory<T> factory);
    }

    /**
     * 当前数据库范围的内建缓存。实例烘焙和日常读取取得同一缓存，不能独立注册或释放。
     * 缓存及其来源不得跨绑定使用。切号或断连后旧任务不能向新的绑定交付结果。
     * 服务端按已验证的账号绑定取用，无有效绑定或权限不足时抛出 {@link SecurityException}。
     */
    Cache cache();

    /**
     * 按模块注册键查询本轮烘焙进度，例如 {@code bakeProgress("docs")}。
     * 初次加载或按需补烘时，仅在确有未命中项需要计算且本轮尚未结束时返回进度。
     * 全部命中、尚未加载、绑定失效或本轮结束时
     * 返回空，界面无需显示进度条。只读当前授权范围，不触发类解析或任务调度。
     */
    Optional<Bake.Progress> bakeProgress(String moduleKey);

    /**
     * 注册桥按本端胜出的 {@link RegisterDatabase} 类登记一次。用扫描元数据校验并索引
     * {@link Bake} 和 {@link DataGetter} 声明，自动登记的读取函数延迟解析目标方法。
     * 登记期间不调用类型提供方，不创建句柄或实例。需要判断接口或创建句柄时只解析目标类型。
     *
     * @param key 存储类的注册键
     * @param type 依据本地注册声明延迟解析的存储类型，不捕获实例或账号
     * @throws IllegalArgumentException 键为空白、含冒号、在本端重复或烘焙函数签名非法
     */
    void registerDatabaseMethod(String key, Supplier<Class<? extends Module>> type);

    /**
     * 登记同步普通读取，例如 {@code registerDataGetter("role:name", RoleStorage::name)}。
     *
     * @param key 注册桥用所属类注册键和方法内部键组成的完整读取键
     * @param method 返回快照的未绑定实例方法
     * @param <T> 存储实例类型
     */
    <T extends Module> void registerDataGetter(String key, DataGetter.Read<T, DataObject> method);

    /** 登记同步监听读取，实例方法在业务参数后接收可空的脏标记。 */
    <T extends Module> void registerDataGetter(String key, DataGetter.Watch<T, DataObject> method);

    /** 登记异步普通读取，返回的阶段须覆盖此次读取的完整生命周期。 */
    <T extends Module> void registerAsyncDataGetter(String key, DataGetter.Read<T, CompletionStage<DataObject>> method);

    /** 登记异步监听读取，监听从返回快照对应的版本开始生效。 */
    <T extends Module> void registerAsyncDataGetter(String key, DataGetter.Watch<T, CompletionStage<DataObject>> method);

    /**
     * 只读取当前快照，不新增或取消监听。支持监听的入口收到的脏标记为 null。
     * 本地读取通过 {@link ModuleHandle#invoke} 调用。格式非法、未知键、权限不足和无效绑定
     * 均在实例化前拒绝，带监听的读取也遵守本约定。
     *
     * @param key 本端可见的完整读取键，例如 {@code role:health}
     * @param args 业务参数，不能与路径参数重名，不用于选择账号
     * @return 授权范围内的数据快照。键无效、拒绝访问、请求过期或读取失败时异常完成
     */
    CompletionStage<DataObject> read(String key, DataObject args);

    /**
     * 读取当前快照，同时持续监听本次查询对应的数据源。普通读取与带监听读取共用
     * 同一个 {@link DataGetter}。订阅需覆盖快照之后的变更，避免在首次读取和登记之间漏报。
     * 读取失败不留下新的订阅，也不取消已有订阅。
     *
     * <p>同一账号绑定、同一读取键、同一查询目标按标记对象身份去重。不同读取可共用一个标记，
     * 任何目标更新提交后都对该目标的所有有效标记调用 {@link DirtyMarkTransfer#markDirty()}。
     * 读取、登记和交付结果都不置净。置净不取消订阅，空闲释放不得丢失有效订阅。
     *
     * <p>COMMON 请求桩弱引用调用方的标记，收到有效变更信号后在本地置脏。
     * 网络接收端按本次绑定校验权限，跨端只传递订阅标识和变更信号，不传递标记对象。
     *
     * @param key 本端可见的完整读取键，例如 {@code role:health}
     * @param args 业务参数，不用于选择账号
     * @param dirty 调用方强持有的脏标记，null 等价于只读取
     * @return 与 {@link #read(String, DataObject)} 相同的快照。传入非空标记但入口不支持监听时，
     *         以 {@link UnsupportedOperationException} 异常完成
     */
    CompletionStage<DataObject> read(String key, DataObject args, DirtyMarkTransfer dirty);
}
