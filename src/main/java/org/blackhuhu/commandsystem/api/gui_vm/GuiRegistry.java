package org.blackhuhu.commandsystem.api.gui_vm;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.cache.RenderCache;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;
import org.blackhuhu.commandsystem.api.gui_vm.config.GuiConfig;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;

import java.util.List;
import java.util.SequencedMap;
import java.util.function.Supplier;

/**
 * 每个逻辑客户端一份的界面注册表。注册桥按两类声明分别选出每个键的胜出版本，
 * 再登记到当前运行时。专用服务端无需加载界面模块或渲染工厂类。
 *
 * <ul>
 *     <li>{@link RegisterGuiModule} 登记共享子模块。继承的 {@link Module#has}、
 *         {@link Module#get} 和 {@link Module#release} 只操作这些子模块。</li>
 *     <li>{@link RegisterRenderLayer} 登记可复用的层工厂。{@link #renderLayers()} 查询声明，
 *         {@link #create(List, DataObject)} 或 {@link Configured} 按需构造独立的界面和层实例。</li>
 * </ul>
 * 两张表的键均区分大小写，可以同名。例如共享资源模块和页面渲染层都可使用 {@code html}。
 * 关闭一个界面不会释放共享模块或注销工厂。
 *
 * <p>注册桥在客户端装配期间串行登记。首次 {@link #init(DataObject)} 成功后结束登记，
 * 后续初始化只刷新模块数据，保留注册项。登记和创建时，参数、声明字段及列表元素
 * 为 null 均抛出 {@link NullPointerException}。
 */
public interface GuiRegistry extends Module {
    /**
     * 按逻辑入口键取得 GUI 后端准备的 {@link GuiConfig}，据此打开界面。
     * 宿主向 Screen 提供已确定来源的视图。注册表、渲染工厂和界面 ID 分配器仍由本客户端共享。
     * 保留 {@link GuiRegistry#create(List, DataObject)} 供程序直接指定层列表。
     */
    interface Configured extends GuiRegistry {
        /**
         * 取得指定来源的视图，不修改已有视图或打开的界面，也不读取配置。
         * 默认视图使用 {@link Build.Scope#LOCAL}。已选包视图在每次 create 时绑定当时获准的包。
         *
         * @param scope 本地项目或当前正式控制包，不接受预览或任意包键
         * @return 仅从指定来源解析入口的视图，同名键不跨范围回退
         */
        Configured forScope(Build.Scope scope);

        /** 使用空业务初值，其他约束与 {@link #create(String, DataObject)} 一致。 */
        GuiVM.Configured create(String entryKey);

        /**
         * 在客户端渲染线程分配界面身份并立即返回。通过 {@link RenderCache.Provider#open} 订阅本键，
         * 异步取得 {@link GuiConfig} 和已装配的 import，校验整份层声明与按键表，
         * 在渲染线程按 {@link LayerInfo#order()} 升序构造层，同序号保持数组顺序。
         * 工厂只收到本层 data，业务初值通过 {@link RenderContext.Configured#initial()} 取得。
         * 首次发布前不接收业务输入。缺少入口、未选包、解析或装配失败由
         * {@link GuiVM.Configured#ready()} 异常报告，不会把未命中的键再当作路径打开。
         *
         * @param entryKey GUI 后端提供的区分大小写的入口键，例如 selector、test 或 drone
         * @param initial 本次打开的业务初值，独立于配置缓存，不能覆盖入口、层或按键
         * @return 独立界面，加载中也可以关闭
         * @throws IllegalArgumentException 键为空白、含冒号、路径分隔符或为点段
         * @throws IllegalStateException 注册表未就绪、已关闭或调用线程错误
         */
        GuiVM.Configured create(String entryKey, DataObject initial);
    }

    /**
     * 单个胜出渲染层的只读声明。四项均来自同一个注册类及其所属模组。
     *
     * @param key {@link RegisterRenderLayer#key()} 声明的层键
     * @param order {@link RegisterRenderLayer#order()} 声明的构造和绘制顺序，同序号由本次请求顺序决定
     * @param implementationVersion 工厂类上 {@link org.blackhuhu.commandsystem.api.util.version.Version} 的值
     * @param provider 提供该工厂的模组 ID
     */
    record LayerInfo(String key, int order, String implementationVersion, String provider) {}

    /**
     * 登记直属界面子模块。登记本身不构造实例，同一客户端的各界面共享该句柄。
     *
     * @param key {@link RegisterGuiModule#key()} 声明的模块键
     * @param handle 注册桥为当前客户端创建的模块句柄
     * @throws IllegalArgumentException 模块键为空白或已登记
     * @throws IllegalStateException 登记已结束
     */
    void registerGuiModule(String key, ModuleHandle<?> handle);

    /**
     * 将胜出层的声明和工厂构造入口一起登记。首次创建包含该键的界面时才构造工厂。
     * 同一键复用成功构造的工厂，构造失败不缓存，下次创建可重试。
     *
     * @param info 选定的层声明
     * @param factory 构造该层工厂的入口，须返回非空工厂
     * @throws IllegalArgumentException 层键、实现版本或来源模组为空白，或层键已登记
     * @throws IllegalStateException 登记已结束
     */
    void registerRenderLayer(LayerInfo info, Supplier<? extends RenderLayer.Factory> factory);

    /**
     * 查询已登记的渲染层，不构造工厂、子模块或界面。可用 {@code containsKey} 检查层是否存在。
     *
     * @return 以层键索引的不可变声明快照。查询时按 order 升序，同序号按层键自然顺序展示。
     *         创建具体界面时同序号的相对顺序由传入的层列表或配置数组决定
     */
    SequencedMap<String, LayerInfo> renderLayers();

    /**
     * 通过程序提供的层列表在客户端渲染线程创建独立界面。先校验完整列表，再为新 GuiVM 分配唯一的本地实例键，
     * 创建一份 {@link RenderContext}。仅构造 layerKeys 指定的层，按各层注册的
     * {@link LayerInfo#order()} 从小到大稳定排序，序号相同的层保持在 layerKeys 中的先后顺序。
     * 例如 popup 和 html 都是 10，base 是 0，传入 [popup, base, html] 时，
     * 构造和绘制顺序均为 [base, popup, html]。空列表创建无层界面。
     *
     * <p>各层收到同一份上下文和业务快照，分别在自己的客户端存储中绑定本次实例键。
     * 全部层构造成功后才允许通过上下文发出指令或跨层读写。界面存活期间不再重新排序。
     *
     * <p>若创建快照包含 {@link GuiVM#KEYBINDINGS}，在首次输入前按字段原始顺序安装按键表。
     * 行为键中的点是名称的一部分，读取 {@link DataObject#values()} 中的原始键。
     * 配置错误抛出 {@link IllegalArgumentException}，不得只装入一部分或遗留界面实例。
     * 读取文件由打开界面的宿主异步完成，创建、渲染和按键回调都不等待文件或网络。
     *
     * <p>工厂构造或层创建失败时，先使本次上下文失效，再按构造的逆序关闭所有已返回的层。
     * 单层清理失败不打断其他层的清理。保留失败层键和原始原因，清理异常作为附加异常。
     *
     * @param layerKeys 所需渲染层的有序注册键列表，同时指定同序号层的相对顺序
     * @param data 本次界面的业务快照，与模块初始化数据分开
     * @return 新建的界面，由调用方在使用结束后调用 {@link GuiVM#close()}
     * @throws IllegalArgumentException 列表包含空白、未注册或重复的层键
     * @throws IllegalStateException 尚未初始化、调用线程错误、工厂或层构造失败或返回 null
     */
    GuiVM create(List<String> layerKeys, DataObject data);
}
