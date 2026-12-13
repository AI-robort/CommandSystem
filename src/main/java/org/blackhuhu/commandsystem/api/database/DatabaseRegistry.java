package org.blackhuhu.commandsystem.api.database;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;

import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/**
 * 客户端和服务端账号共用的存储注册表。注册桥按逻辑端向主表登记一次存储类和读取入口。
 * 客户端使用一份本地表。服务端各账号共享主表的声明，独立持有已访问的模块句柄。
 *
 * <p>数据库读取键统一写作 {@code 注册键:内部键}，区分大小写。以第一个冒号为界，
 * 两段都不得为空白。前缀精确匹配 {@link RegisterDatabase#key()}，剩余部分在该存储的路径树中
 * 按 {@link DataGetter#key()} 完整匹配。{@link FileModule} 直属子模块的读取方法也登记到父存储的树中。
 * 子模块键仅在父模块上查找，不作为额外前缀或路径段。没有默认前缀。
 * {@link Module#has}、{@link Module#get} 和 {@link Module#release}
 * 继续只接受注册键。相同注册键的读取、烘焙和直接访问共用当前范围内的同一个句柄。
 *
 * <p>{@code read("role:health", args, dirty)} 按 {@link DataGetter} 声明读取业务快照。
 * {@code readFile("controlPack:pages/main.html", dirty)} 调用本地 {@link DataGetter.File}，
 * 只向来源传入内部键和原标记。两种获取方法独立校验类型和权限，不互相回退。
 * 网络请求只允许访问显式导出的 COMMON 数据获取方法，不能借助前缀访问本地文件。
 *
 * <p>文件处理方法用同一 {@code read} 入口，例如 {@code read("pack:pages/main.html", empty, dirty)}。
 * 文件路径直接来自读取键，参数对象必须为空。未命中处理方法时拒绝请求，不自动返回原文。
 * 带 {@link Bake} 时自动复用同版成品。命中也须通过所属来源登记原标记，
 * 由调用方应用后确认。解除监听使用完整文件键和原标记，和 {@link #readFile} 共用关联。
 *
 * <p>注册桥按 {@link DataGetter} 的方法签名选择普通或带监听的同步、异步入口。
 * 四种登记与文件处理方法共用同一棵树，手工登记也接受完整路径模板。不同存储允许同名内部键。
 * 键格式非法、模板终点重复、所属存储未登记或签名、归属端不合法时，
 * 拒绝登记并抛出 {@link IllegalArgumentException}。
 * 主表只保存未绑定的读取函数，不得捕获存储实例。
 * 客户端按校验通过的 COMMON 声明生成同模板、同监听能力的请求桩，
 * 只传具体键和原始业务参数。服务端按完整路径匹配后检查公开范围，再绑定路径参数。
 * 不要求客户端登记对应的本地存储。
 *
 * <p>数据库初始化时创建 {@code config/command_system/} 及其 {@code cache/} 子目录，
 * 保留已有内容，再更新初始化快照和已有句柄。无法创建目录或同名文件占用路径时初始化失败。
 * 即使未创建存储实例或尚未绑定账号，也会准备这两个目录。登记、初始化、查询进度和取得缓存均不会
 * 为烘焙创建存储。只有实际访问使某个存储产生新实例且首次初始化成功，才触发该实例的
 * 独立 {@link Bake} 方法及启用预热的文件处理方法。并发首次访问只创建一个可用实例，只触发一轮。
 *
 * <p>所有存储均按需加载。首次访问通过权限和类型检查后，按注册键原子取得或
 * 创建句柄，新句柄先接收最近一次成功的初始化快照。检查和释放不补建存储，
 * 释放未加载的实例返回 false。进行中的异步调用持有句柄直至实际工作结束。
 */
public interface DatabaseRegistry extends Module, FileSource {
    /**
     * 当前数据库范围的内建缓存。实例烘焙和日常读取取得同一缓存，不能独立注册或释放。
     * 缓存及其来源不得跨绑定使用。切号或断连后旧任务不能向新的绑定交付结果。
     * 服务端按已验证的账号绑定取用，无有效绑定或权限不足时抛出 {@link SecurityException}。
     */
    Cache cache();

    /**
     * 获取当前绑定的内建文件根视图。参数是来源注册键 {@code command_system} 或 {@code controlPack}，
     * 不能传路径或选包键。不加载文件正文，不提前构造存储。其他键抛出 {@link IllegalArgumentException}。
     * 访问已失效绑定抛出 {@link SecurityException}。
     *
     * @param source 来源注册键
     * @return 只读根视图，实际读取使用 {@link #readFile}
     */
    FileRoot fileRoot(String source);

    /**
     * 按模块注册键查询本轮烘焙进度，例如 {@code bakeProgress("controlPack")}。
     * 初次加载或换包后按需补烘时，仅在确有未命中项需要计算且本轮尚未结束时返回进度。
     * 全部命中、尚未加载、绑定失效或本轮结束时
     * 返回空，界面无需显示进度条。只读当前授权范围，不触发类解析、读盘或任务调度。
     */
    Optional<Bake.Progress> bakeProgress(String moduleKey);

    /**
     * 注册桥按本端胜出的 {@link RegisterDatabase} 类登记一次。用扫描元数据校验并索引
     * {@link Bake} 和 {@link DataGetter} 声明，自动登记的读取函数延迟解析目标方法。
     * 登记期间不调用类型提供方，不创建句柄或实例。需要判断接口或创建句柄时只解析目标类型。
     * 对实现 {@link FileSource} 的胜出类，按模块登记唯一的 {@link DataGetter.File}，
     * 延迟绑定其 {@link FileSource#readFile}，无需逐个登记路径，禁止为文件获取方法建立跨端请求桩。
     *
     * @param key 存储类的注册键
     * @param type 依据本地注册声明延迟解析的存储类型，不捕获实例或账号
     * @throws IllegalArgumentException 键为空白、含冒号、在本端重复或烘焙函数签名非法
     */
    void registerDatabaseMethod(String key, Supplier<Class<? extends Module>> type);

    /**
     * 文件网获取原文和文件戳的唯一入口。按完整键选择已登记的 {@link DataGetter.File}，
     * 在已授权的存储句柄上执行。根、各级依赖、重试和缓存命中都必须携带该根原有的标记。
     * 不能绕过文件获取方法直接访问文件、归档、资源管理器、存储实例或缓存。
     *
     * @param key 完整文件键
     * @param dirty 原标记，只有文件网以外的单次无监听读取可传 null
     * @return 经权限和版本复核的文件快照
     */
    @Override
    CompletionStage<FileSource.Snapshot> readFile(String key, DirtyMarkTransfer dirty);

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
     * @param args 业务参数，不能与路径参数重名，不用于选择账号。文件处理传空对象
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

    /**
     * 确认本轮文件刷新。调用方按自身周期检查 {@link DirtyMarkTransfer#isDirty()}，
     * 用原键和原标记重新读取整组文件，成功应用后再调用本方法。失败或取消时保留脏状态。
     *
     * <p>此方法只由调用方显式调用，读取和烘焙完成时不会自动调用。即使已脏也要记录后续变更。
     * 只有整组文件都已覆盖最近的变更，调用方才能通过此方法将原标记原子置净。
     * 文件网的一组是一个调用方持有的一个根和该根本轮的全部可达文件。
     * 只有这一组的图成功发布、应用且仍为最新才能确认。任何一项未覆盖、失败、取消，
     * 或从本轮开始到确认之间收到过新通知，均不得清除。确认只作用于传入的原标记。
     * 同一标记只用于本数据库中一起刷新的文件，同一组各轮刷新不得重叠。
     *
     * @return 确认时全部为最新版本且标记已净时为 true，否则保留脏状态并返回 false
     */
    boolean markCleanIfCurrent(DirtyMarkTransfer dirty);
}
