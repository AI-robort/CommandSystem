package org.blackhuhu.commandsystem.api.sub_system.html.tree;

import org.blackhuhu.commandsystem.api.sub_system.html.HtmlPage;
import org.blackhuhu.commandsystem.api.sub_system.html.diff.LoadRequest;
import org.blackhuhu.commandsystem.api.sub_system.html.file.scope.CompiledTree;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.update.HtmlUpdateFrame;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.update.ReloadForest;

import java.util.Optional;
import java.util.OptionalLong;

/**
 * 每个 HTML 页面独占一对渲染树。current 是最后一次完整发布的版本，pending 是本次构建。
 * 首次装载时 current 为空。后台构建期间，旧版本的几何、样式、值、命中关系与事件绑定保持可用。
 *
 * <p>页面宿主负责调度。不同页面可共用工作池，同页至多一个候选批次。
 * 文件读取及依赖解析先异步准备，更新帧和必要的排布帧依次独占候选树。
 * 后台任务不持有阻止当前帧读取的整树写锁。双缓冲采用写时复制。
 * 新一批先共享基准树的不可变数据，禁止在开始构建时深复制整棵树。
 * 首次实际写入变化时只分离受影响的数据与连接它的必要路径，不能回写当前树。
 * 构建编号只区分版本，逻辑身份、作用域私有 LuaRef 和共享绘制方法不随编号重建。
 */
public interface RenderTreeBuffer extends AutoCloseable {
    /** IDLE 表示当前没有任务，READY_TO_PUBLISH 表示候选已经封存，等待帧间切换。 */
    enum Phase { IDLE, LOADING, UPDATING, LAYOUT, READY_TO_PUBLISH, FAILED, CLOSED }

    /**
     * 页面可公开的进度快照，不能通过它访问正在写入的树。
     * @param generation 页内递增的构建编号，尚未开始时为 0。失败和取消后不复用
     * @param phase 采样时的阶段
     * @param completed 本阶段已完成的工作量，非负，同一阶段内不倒退
     * @param total 已知总量时不小于 completed，未知时为空，界面显示不定进度
     */
    record Progress(long generation, Phase phase, long completed, OptionalLong total) {}

    /**
     * 一次绘制、输入分发或外部读取所固定的页面视图。当前树、进度和错误来自同一次采样。
     * 调用者用 try-with-resources 归还，归还后不能继续使用其节点、槽或事件句柄。
     * 旧树在最后一个读取者归还前不能回收或作为下一份可写缓冲复用。
     * 归还旧视图只释放其独占资源，已由新版延续的组件状态、订阅和 LuaRef 仍然有效。
     * 输入从命中测试到事件提交使用同一份视图，首屏没有当前树时不向业务节点派发。
     */
    interface View extends AutoCloseable {
        /** 只交付已完整发布的入口。首次加载或首次加载失败时为空。 */
        Optional<RenderRoot> current();

        /** 正在准备的版本可以比 current 更新。 */
        Progress progress();

        /** 最近一次构建错误，下一次成功发布后清除。 */
        Optional<Throwable> lastError();

        /** 仅释放这次读取，重复调用安全。 */
        @Override void close();
    }

    /**
     * 单次后台工作的凭证，绑定到页面身份和构建编号。只由当前任务持有，不能交给渲染器。
     * 异步结果应用前须核对归属。已取消、过期或关闭页面的任务不得再发布进度或版本。
     */
    interface Pending {
        long generation();

        /** 本批开始时固定的只读基准，首次加载为空。批次结束时自动解除持有。 */
        Optional<RenderRoot> base();

        /**
         * 从本批固定的基准创建写时复制入口。返回的候选使用本批 generation，
         * 继承基准的 {@link RenderRoot#identity()} 和同一个私有 LuaRef。
         * 重复取得返回同一草稿。读取、匹配、测量或取得编辑入口均不触发数据复制。
         *
         * <p>首次加载或入口作用域不兼容时，宿主改用 {@link CompiledTree#newRoot}
         * 创建独立入口。每批只向 {@link #beginUpdate} 交付一个候选根。
         *
         * @throws IllegalStateException 无基准、批次已失效或候选已交付
         */
        RenderRoot.Draft forkRoot();

        /** 页面关闭、来源被替换或本次工作被撤销后返回 true，供耗时工作在安全点退出。 */
        boolean cancelled();

        /** 报告当前阶段的工作量。阶段由装载、更新与排布的交接推进。 */
        void report(long completed, OptionalLong total);

        /**
         * 加载完成后进入 UPDATING，成功接管本批候选根和重载批次。失败时仍由调用方清理尚未交付的资源。
         * @throws IllegalArgumentException 候选根的页面、构建编号或重载批次不匹配
         * @throws IllegalStateException 本次工作已失效或已经创建更新帧
         */
        HtmlUpdateFrame beginUpdate(LoadRequest request);

        /** 丢弃本次候选并进入 FAILED。有效目标退回森林，保留当前树及其消费检查点。过期回报无效。 */
        void fail(Throwable cause);

        /** 幂等取消。只释放本次持有的资源，不清除后来登记的通知，不撤下当前树。 */
        void cancel();
    }

    /** 与 {@link HtmlPage#acquire()} 共用同一读取入口，不等待后台任务。关闭后抛出 IllegalStateException。 */
    View acquire();

    /** 供页面查询最新阶段。关闭后返回 CLOSED，不延长当前树或候选的寿命。 */
    Progress progress();

    /**
     * 为首次加载或一批待处理变化预留候选缓冲，进入 LOADING。
     * 正在构建、等待发布或已退役的旧缓冲仍被读取时返回空并保留工作。
     * 读取当前版本不妨碍使用空闲缓冲构建下一版。预留缓冲不会复制节点、创建 Ref 或重新订阅。
     * @throws IllegalStateException 页面已关闭
     */
    Optional<Pending> begin();

    /**
     * 客户端在上一帧结束、下一帧取得视图前尝试切换，不等待未结束的更新或排布。
     * 渲染和输入分发中途都不得切换。同一版本同时用于画面、命中和事件路由。
     * 只允许当前页面、当前批次、基准版本和视口约束仍有效的完整候选发布。
     * 一次切换涵盖整页子树、几何、绘制输入、命中与事件绑定。成功后确认对应
     * {@link ReloadForest.Batch} 和实际使用的来源版本，保留构建期间新增的工作。
     * 失效候选只可丢弃或退回重试，不能覆盖较新页面。
     *
     * @return 本次确实切换到新版本时为 true
     */
    boolean publishReady();

    /** 幂等关闭，停止接收工作与读取，取消候选并禁止再分发事件。旧视图归还后释放其独占资源。 */
    @Override void close();
}
