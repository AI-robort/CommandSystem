package org.blackhuhu.commandsystem.api.database;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;

import java.util.concurrent.CompletionStage;

/**
 * 客户端和服务端账号共用的存储注册表。注册桥按逻辑端向主表登记一次存储类和读取入口。
 * 客户端使用一份本地表。服务端各账号共享主表的声明，各自只保存访问过的模块句柄。
 *
 * <p>{@link Module#has} 只检查主表中的类型。模块内部可用 {@link Module#get} 按存储键
 * 和接口取得本地实例。网络请求和数据桩通过 {@link #read(String, DataObject)} 按读取键取得快照。
 * 同一存储键的 get 和所有本地读取入口共用当前范围内的同一个句柄。
 *
 * <p>注册桥按 {@link DataGetter} 的方法签名选择普通或带监听的同步、异步入口。
 * 四种登记共用读取键空间。键为空白、读取键重复、所属存储未登记或签名、归属端不合法时，
 * 拒绝登记并抛出 {@link IllegalArgumentException}。主表只保存未绑定的读取函数，
 * 不得捕获存储实例。客户端按校验通过的 COMMON 声明生成同键、同监听能力的请求桩，
 * 不要求客户端登记对应的本地存储。
 *
 * <p>首次访问通过权限和类型检查后，按存储键原子取得或创建句柄。新句柄先接收当前范围
 * 最近一次成功的初始化快照，再按需构造实例。并发首次访问不得创建多份可用实例。
 * {@link Module#init} 只更新快照和已有句柄。{@link Module#release} 只尝试释放已有实例，
 * 未访问的键返回 false。检查、刷新和释放都不会补建未访问的存储项。
 */
public interface DatabaseRegistry extends Module {
    /**
     * 注册桥为本端胜出的 {@link RegisterDatabase} 类登记一次。登记不触发模块构造。
     * 客户端持有本端句柄。服务端主表只从 {@link ModuleHandle#type()} 取得注册类型，
     * 不保留或复制传入句柄的实例、初始化快照和调用状态。登记时无需绑定账号。
     *
     * @param key 存储类的注册键
     * @param handle 本端注册桥为该类提供的句柄
     * @throws IllegalArgumentException 键为空白或在本端重复
     */
    void registerDatabaseMethod(String key, ModuleHandle<?> handle);

    /**
     * 登记同步普通读取，例如 {@code registerDataGetter("role.name", "role", RoleStorage::name)}。
     *
     * @param key 完整的数据获取键
     * @param moduleKey 所属存储类的注册键
     * @param method 返回快照的未绑定实例方法
     * @param <T> 存储实例类型
     */
    <T extends Module> void registerDataGetter(String key, String moduleKey, DataGetter.Read<T, DataObject> method);

    /** 登记同步监听读取，实例方法在业务参数后接收可空的脏标记。 */
    <T extends Module> void registerDataGetter(String key, String moduleKey, DataGetter.Watch<T, DataObject> method);

    /** 登记异步普通读取，返回的阶段须覆盖此次读取的完整生命周期。 */
    <T extends Module> void registerAsyncDataGetter(String key, String moduleKey,
                                                    DataGetter.Read<T, CompletionStage<DataObject>> method);

    /** 登记异步监听读取，监听从返回快照对应的版本开始生效。 */
    <T extends Module> void registerAsyncDataGetter(String key, String moduleKey,
                                                    DataGetter.Watch<T, CompletionStage<DataObject>> method);

    /**
     * 只读取当前快照，不新增或取消监听。支持监听的入口收到的脏标记为 null。
     * 本地读取通过 {@link ModuleHandle#invoke} 调用。未知键、权限不足和无效绑定不触发存储实例化。
     *
     * @param key 本端可见的数据获取键
     * @param args 业务参数，不用于选择账号
     * @return 授权范围内的数据快照。未知键、拒绝访问、请求过期或读取失败时异常完成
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
     * @param key 本端可见的数据获取键
     * @param args 业务参数，不用于选择账号
     * @param dirty 调用方强持有的脏标记，null 等价于只读取
     * @return 与 {@link #read(String, DataObject)} 相同的快照。传入非空标记但入口不支持监听时，
     *         以 {@link UnsupportedOperationException} 异常完成
     */
    CompletionStage<DataObject> read(String key, DataObject args, DirtyMarkTransfer dirty);
}
