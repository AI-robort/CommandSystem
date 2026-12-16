package org.blackhuhu.commandsystem.api.gui_vm;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.gui_vm.config.GuiConfig;
import org.blackhuhu.commandsystem.api.gui_vm.config.GuiSource;

import java.util.concurrent.CompletionStage;

/**
 * 每个 GuiVM 拥有独立的渲染上下文。各层共享同一界面身份。更换前台界面、切换输入目标
 * 或开始下一帧都不会改变其归属。
 *
 * <p>例如 A、B 都有 HTML 层和弹窗层。A 的 HTML 层调用
 * {@code context.execute("popup show 42")} 时，后端按指令找到弹窗处理方法，
 * 并将 A 的上下文注入该方法。处理方法按目标层键 top_popup 取得客户端的
 * {@link RenderLayerStore}，使用注入的上下文提交弹窗数据。存储通过 {@link #hasLayer}
 * 和 {@link #guiVmId()} 确认目标属于 A。即使 B 在前台，也不能改投 B。
 *
 * <p>异步调用保留发起时的上下文。提交界面变更时须回到客户端渲染线程，
 * 在同一次操作中复核目标层并写入。关闭后即使编号被复用，旧上下文也永远失效。
 * 支持 {@link Command.Watch} 的上下文对每条回执复核原界面，开始关闭时取消全部监听。
 */
public interface RenderContext {
    /**
     * 从渲染缓存装配的层使用此扩展。工厂可在构造时取得初值和后端已准备的依赖，
     * 不需要知道 Screen 的具体类型。热更新时为候选层提供隔离的上下文视图，沿用同一界面 ID。
     * 发布前该视图的 isOpen 为 false，不能发出指令或改变已发布的记录。发布后各有效视图共享
     * 最新层集合。回滚或移除时只停用对应视图，未替换层的上下文及监听保持有效。
     */
    interface Configured extends RenderContext, GuiSource.Keyed {
        /**
         * 宿主通过 {@link GuiRegistry.Configured#create(String, DataObject)} 提供的本次界面初值。
         * 仅传入口键时为空对象。各层共享此只读快照，配置热更新不重置仍在使用的业务数据。
         */
        DataObject initial();

        /**
         * 从本版 {@link GuiConfig#imports()} 按别名取得后端已准备的直接依赖。只读当前渲染快照，
         * 不暴露文件网、来源或任意文件读取能力。候选视图和旧视图分别使用自己的版本。
         *
         * @param alias GUI 配置中的直接导入别名，例如 main
         * @param type 原始声明约定的静态成品类型
         * @param <T> 静态成品类型
         * @return 已获准的只读成品，不能持有运行实例
         * @throws IllegalArgumentException 别名无效、未声明或成品类型不符
         * @throws IllegalStateException 本视图已经失效
         */
        <T> T imported(String alias, Class<T> type);
    }

    /** 与所属 {@link GuiVM#id()} 相同的本地实例键。编号可回收，单独持有编号不授予读写权限。 */
    int guiVmId();

    /** 所属层随界面发布后生效，开始关闭、创建失败或视图被替换时失效。允许异步查询。 */
    boolean isOpen();

    /**
     * 只检查该界面实际装入的层，忽略输入激活状态。允许异步查询，结果仅反映查询时刻。
     *
     * @param key {@link RegisterRenderLayer#key()} 声明的层键
     * @return 上下文有效且该层已装入时为 true
     * @throws NullPointerException 层键为 null
     * @throws IllegalArgumentException 层键为空白
     */
    boolean hasLayer(String key);

    /**
     * 通过后端发出指令。宿主隐式绑定本上下文，调用者无需填写界面键。
     * 同一界面的跨层消息由客户端本地 {@link Command} 处理。指令文本、业务字段和
     * 网络请求均不能指定或覆盖来源界面。跨端调用只在客户端保留上下文。
     *
     * @param input 与 {@link BackendRegistry#execute(String)} 相同的指令文本
     * @return 后端的统一异步回执。上下文尚未生效或已失效时返回
     *         {@link BackendRegistry.Code#UNAVAILABLE}，不调用指令方法
     */
    CompletionStage<DataObject> execute(String input);
}
