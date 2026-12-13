package org.blackhuhu.commandsystem.api.sub_system.html.css;

import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_notification.NotificationToken;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_notification.WeakNotificationRegistry;

import java.util.List;
import java.util.function.Consumer;

/**
 * 单文件 CSS 规则容器的只读接口：保存一个 CSS 文件或一个 HTML 文件自身的全部样式规则。
 *
 * <p>每次文件更新都由 CSS 内部重新解析整个文件，成功后整批替换本容器的规则列表，
 * 不对旧列表增量增删；失败时保留上次成功发布的规则和文件更新戳。
 * 文件读取、解析、重装及生产戳更新不通过本接口暴露给外部。
 * 本容器提供来源、规则、版本查询与更新通知，不执行匹配、不保存运行游标或栈。
 * HTML 的自身样式和引用文件分别保留各自的容器，不合并成失去来源的平表。
 *
 * <p>完整规则及文件戳发布后自动通知；成功发布新文件版本即通知，即使规则内容等价。
 * 回调只用于计算并登记受影响节点，不缓存规则副本、不修改实例树、不启动更新帧。
 * 外部在重载森林非空时创建更新帧，帧内经 token.get() 读取本来源并核对其戳。
 */
public interface CssRuleList {

    /** 所属 CSS 或 HTML 文件的稳定路径，供来源追踪和文件级更新定位。 */
    String file();

    /**
     * 当前文件上次成功全量解析并发布的全部规则，按文件中的声明顺序排列。
     * 返回只读快照，后续文件重装不修改已返回的列表或其中的规则、执行块；
     * 尚未装载或文件没有规则时返回空列表。
     */
    List<CssRule> rules();

    /**
     * 当前规则列表的文件更新版本戳，不是毫秒时间或磁盘文件修改时间。
     * 内部文件发布方维护私有生产戳，尚未成功装载时为 0；
     * 每次文件更新成功发布完整规则产物后推进一次，不在解析或装载中途推进。
     * 即使新文件版本解析出的规则与旧版本等价，成功发布该文件更新仍推进戳；
     * 读取、匹配及失败的重装不推进戳。
     *
     * <p>返回稳定的只读视图，不为 null，不暴露可被强转后调用 now() 的
     * ProducerStamp 本体。外部可保存 value() 的刻度或使用 ConsumerStamp
     * 记录已采纳的文件版本，只比对是否同版，不比较刻度大小。
     * 此戳表示本文件的规则产物版本，与 CssIdentity 的节点数据修改戳独立。
     */
    Stamp stamp();

    /**
     * 登记规则来源更新回调；只登记，不立即通知，调用方须强持有返回的身份证。
     * 正常通知及 token.get() 返回本容器；来源移除时通知一次 null，此后 get 返回 null。
     * 同一容器重装保留订阅；独立冻结规则副本不转接活动来源的订阅。
     * 注册、取数及广播遵守来源所属线程；弱引用清理及异常规则同 WeakNotificationRegistry。
     *
     * @param listener 来源更新后的处理函数，非 null
     * @return 可主动取数的订阅凭证，非 null
     * @throws NullPointerException listener 为 null
     * @throws IllegalStateException 访问线程错误或来源已移除
     */
    NotificationToken<CssRuleList> subscribe(Consumer<? super CssRuleList> listener);

    /**
     * 同步通知有效身份证当前来源，移除发布使用 null；本方法不改规则或戳，不检查变化。
     * 与文件网一起发布时，须先完成文件图内部提交并退出其锁，再执行外部回调。
     * 回调内新增订阅下一轮参与，禁止同一来源重入；失败不回滚已经发布的规则与戳。
     * 回调不得同步重载文件、改树或创建更新帧；移除通知后来源停止接受注册和广播。
     *
     * @throws IllegalStateException 线程错误、来源已移除或同一来源正在广播
     * @throws RuntimeException 回调失败，在其他有效项尝试后汇总抛出；Error 立即传播
     * @see WeakNotificationRegistry#notifySubscribers(Object)
     */
    void notifySubscribers();
}
