package org.blackhuhu.commandsystem.api.database;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.bridge.DataHandle;
import org.blackhuhu.commandsystem.api.database.bridge.RegisterDataHandle;
import org.blackhuhu.commandsystem.api.database.cache.Bake;
import org.blackhuhu.commandsystem.api.database.cache.Cache;
import org.blackhuhu.commandsystem.api.database.command_system.CommandSystemFiles;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.preview.ControlPackPreview;
import org.blackhuhu.commandsystem.api.sub_system.control_pack.transfer.ControlPackTransfer;

import java.util.Optional;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/**
 * 客户端和服务端账号共用的存储注册表。注册桥按逻辑端向主表登记一次存储类和读取入口。
 * 客户端使用一份本地表。服务端各账号共享主表的声明，独立持有已访问的模块句柄。
 *
 * <p>数据库读取键统一写作 {@code 前缀:内部键}，区分大小写。以第一个冒号为界，
 * 两段都不得为空白。普通业务前缀匹配 {@link RegisterDatabase#key()}，
 * 文件前缀匹配 {@link CommandSystemFiles} 下公开文件来源的 {@link RegisterFileMethod#key()}。
 * 两者在同一读取命名空间内不得冲突。私有文件项不参与前缀分派。
 * 业务查询用内部键在该存储的路径树中按 {@link DataGetter#key()} 完整匹配。
 * 文件模板只补齐注册根以内的下属相对目录，
 * {@link FileModule} 各级子模块的读取方法均登记到所属存储的树中。
 * 子模块键仅在父模块上查找，不作为额外前缀或路径段。没有默认前缀。
 * {@link Module#has}、{@link Module#get} 和 {@link Module#release}
 * 只查询本级直属注册键。先取 {@link CommandSystemFiles#KEY} 再向文件系统查询具体来源。
 * 本表的文件操作直接委托给同一绑定的文件系统，不需要调用方手工解析前缀。
 * 同一来源的读取、烘焙和直接访问共用当前范围内的同一个句柄。
 *
 * <p>每个公开文件来源通过自己的注册键提供读取入口。例如
 * {@code readFile("CustomGuiSetting:pages/main.html", dirty)} 由 CustomGuiSetting 读取
 * {@code config/command_system/custom_gui_setting/pages/main.html}。磁盘文件根下任意深度的普通文件
 * 均可直接取得原文，无需为每个子目录或文件登记处理方法。下属模块沿用所属系统的前缀。
 *
 * <p>{@code read("role:health", args, dirty)} 按 {@link DataGetter} 声明读取业务快照。
 * {@code readFile("controlPack:pages/main.html", dirty)} 调用本地 {@link DataGetter.File}，
 * 只向来源传入内部键和原标记。两种获取方法独立校验类型和权限，不互相回退。
 * 跨端业务查询只允许访问显式导出的 COMMON 数据获取方法。客户端控制包来源另经数据库的
 * {@link ControlPackTransfer} 分别取得正式包的公开文件或详情预览文件，不向网络开放任意文件键或本地处理方法。
 *
 * <p>文件处理方法用同一 {@code read} 入口，例如 {@code read("CustomGuiSetting:pages/main.html", empty, dirty)}。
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
 * <p>主表初始化时先创建并初始化 {@link CommandSystemFiles}，由它准备项目目录和固定子目录。
 * 目录就绪后再安装默认页面、扫描控制包并更新已有业务句柄。目录准备不依赖世界或账号，
 * 也不构造文件处理项。重复初始化只补缺，路径冲突或无法创建时拒绝本次初始化。
 * 登记、初始化、查询进度和取得缓存均不会
 * 为烘焙创建存储。只有实际访问使某个存储产生新实例且首次初始化成功，才触发该实例的
 * 独立 {@link Bake} 方法及启用预热的文件处理方法。并发首次访问只创建一个可用实例，只触发一轮。
 *
 * <p>其余业务存储按需加载。首次访问通过权限和类型检查后，按注册键原子取得或
 * 创建句柄，新句柄先接收最近一次成功的初始化快照。检查和释放不补建存储，
 * 释放未加载的实例返回 false。进行中的异步调用持有句柄直至实际工作结束。
 */
public interface DatabaseRegistry extends Module, FileSource {
    /**
     * 业务句柄注册扩展。宿主统一收集方法，向调用者只提供 {@link DataHandle.Access}。
     * {@link DataHandle.Access#open} 只返回句柄。现有文件读取、烘焙和快照接口保持独立，
     * 不得用 read 或 readFile 调用句柄入口，也不得用 open 直接取得存储实例。
     */
    interface WithHandles extends DatabaseRegistry, DataHandle.Access {
        /**
         * 按完整键登记未绑定的句柄签发方法。与 {@link RegisterDataHandle} 共用键表，
         * 登记不创建模块或句柄。调用时由宿主确定当前帧、端与存储范围。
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
     * 获取本端已登记的独立磁盘文件根或当前选包根的只读视图。
     * {@code fileRoot("CustomGuiSetting")} 列出该模块目录及其各级子目录下的文件。
     * 枚举结果相对于对应的根，不加载正文，不提前构造存储。
     * 未知来源、普通业务模块、路径或选包键抛出 {@link IllegalArgumentException}。
     * 打开详情不会切换此根。预览只能从对应的 {@link ControlPackPreview#files()} 进入。
     * 访问已失效绑定抛出 {@link SecurityException}。
     *
     * @param source 文件来源注册键，不带冒号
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
     * 文件系统的下属项由 {@link RegisterFileMethod} 装配。每个公开来源只绑定一个
     * {@link DataGetter.File} 入口，文件系统本身不导出前缀。注册桥不生成远端文件访问能力。
     * 控制包传输由数据库宿主绑定到当前选包或独立授权的预览。登记来源不会自动打开预览。
     *
     * @param key 存储类的注册键
     * @param type 依据本地注册声明延迟解析的存储类型，不捕获实例或账号
     * @throws IllegalArgumentException 键为空白、含冒号、在本端重复或烘焙函数签名非法
     */
    void registerDatabaseMethod(String key, Supplier<Class<? extends Module>> type);

    /**
     * 按前缀找到所属系统登记的 {@link DataGetter.File}，用根内相对路径取得原文和文件戳。
     * 读取原文不要求命中 {@link DataGetter#key()} 模板。禁止通过父目录、符号链接或目录连接
     * 越出所属文件根。缺少前缀、来源未知、文件缺失或越界时异常完成，不回退到项目目录或其他系统。
     * {@link #bakeFile} 和 {@link #unwatchFile} 使用相同的文件键和来源。
     *
     * <p>文件网通过本入口读取根和获准引用的依赖，重试和缓存命中也须携带原标记。
     * 数据库不判断文件之间的引用关系，不会将本地直读能力作为跨端查询导出。
     * 客户端的 {@code controlPack:} 读取由本地模块异步核对服务端公开版本并按需取得字节，
     * 交付本地身份和版本戳。服务端接收方只处理获准的包内相对键，不转发任意前缀。
     * {@code controlPackPreview:} 仅在数据库为该次详情建立的访问范围内有效。
     * 普通视图即使收到完整预览键也必须拒绝，不能据此创建预览或借用其他页面的授权。
     *
     * @param key 完整文件键，例如 {@code CustomGuiSetting:main.html} 或 {@code shared:lib/math.lua}
     * @param dirty 原标记，只有文件网以外的单次无监听读取可传 null
     * @return 经来源和版本复核的文件快照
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
     * 只有这一组的图成功发布、应用且仍为最新才能确认。远端文件也须覆盖本端收到的最新变更，
     * 服务端本地标记置净不会代替客户端确认。任何一项未覆盖、失败、取消，
     * 或从本轮开始到确认之间收到过新通知，均不得清除。确认只作用于传入的原标记。
     * 同一标记只用于本数据库中一起刷新的文件，同一组各轮刷新不得重叠。
     *
     * @return 确认时全部为最新版本且标记已净时为 true，否则保留脏状态并返回 false
     */
    boolean markCleanIfCurrent(DirtyMarkTransfer dirty);
}
