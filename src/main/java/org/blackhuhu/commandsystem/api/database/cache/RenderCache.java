package org.blackhuhu.commandsystem.api.database.cache;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.command_system.build_config.Build;

import java.util.concurrent.CompletionStage;

/**
 * 后端准备的单个渲染资源的交付视图。复用 {@link Cache} 的在途计算和成品。
 * 只负责取得候选、确认版本与释放，不解释 Build、不选择文件读取方式或创建渲染层。
 * 与普通业务数据和非渲染文件的缓存互不影响。
 *
 * @param <T> 可跨线程共享的只读静态渲染数据
 */
public interface RenderCache<T> extends AutoCloseable {
    /**
     * 提供渲染数据的后端模块可以实现此接口。预热和按需打开共用同一份构建结果。
     * @param <T> 该模块提供的静态数据类型
     */
    @FunctionalInterface
    interface Provider<T> {
        /**
         * 立即取得独立视图。来源、当前账号和包由宿主核对，不从键或初值取得授权。
         * @param scope 宿主选定的项目或当前正式包
         * @param entryKey 后端已准备的逻辑入口键，不能用路径代替
         * @param dirty 此视图独占的标记，入口、参数或影响成品的依赖变化时置脏
         * @return 由调用方持有并关闭的视图，不等待文件或网络
         * @throws IllegalArgumentException 键格式无效或标记已被占用
         * @throws IllegalStateException 来源无有效绑定或模块已释放
         */
        RenderCache<T> open(Build.Scope scope, String entryKey, DirtyMarkTransfer dirty);
    }

    /** 同一版本的入口和静态结果。快照身份只属于本次读取和当前视图。 */
    interface Snapshot<T> {
        /** 后端实际使用的规范文件键，供界面定位来源，不授予文件读取权限。 */
        String path();

        /** 不含界面身份、业务初值、可变渲染树、Lua Ref 或监听。 */
        T data();
    }

    /**
     * 异步取得后端正在准备或已经完成的候选。缺失、失败或过期时异常完成。
     * 新读取取代尚未确认的旧候选。仅在原授权有效时允许旧画面继续使用。
     */
    CompletionStage<Snapshot<T>> read();

    /**
     * 帧间切换前一起核对来源、授权、入口参数和后端报告的成品版本。
     * 成功时确认并置净本视图标记。后到通知不能丢失。
     * @param snapshot 本视图最近一次读取的候选
     * @return 外来、过期、已撤销或已关闭时为 false，不得发布
     */
    boolean markCleanIfCurrent(Snapshot<T> snapshot);

    /** 放弃未发布的候选，保留有效旧版及恢复监听。重复调用不影响其他使用者。 */
    void discard(Snapshot<T> snapshot);

    /** 取消本视图的等待，归还持有并退订。重复关闭无副作用，不取消其他视图的共享计算。 */
    @Override void close();
}
