package org.blackhuhu.commandsystem.api.sub_system.html.file;

import org.blackhuhu.commandsystem.api.sub_system.html.css.CssRuleList;
import org.blackhuhu.commandsystem.api.sub_system.html.file.scope.CompiledTree;
import org.blackhuhu.commandsystem.api.sub_system.html.file.scope.LuaEventSource;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library.LuaCodePage;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_file.LuaFileDetail;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_runtime.LuaRuntime;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_notification.NotificationToken;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_notification.WeakNotificationRegistry;

import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/**
 * CompiledFile —— 一个 HTML 文件成功编译后的不可变产物快照。
 *
 * <p><b>整体发布</b>：文件重编译成功时用新快照替换旧引用，不原地修改；失败时保留
 * 上一次成功的快照，不产出半成品。
 *
 * <p><b>独立模块戳</b>：import、文件树、css、lua 代码各有自己的版本，更新遍历在当前位置
 * 分别核对和处理，不使用整体版本一刀切。通知先登记受影响目标及重载等级，
 * 更新帧按实际读取的各模块版本核对变化，整页发布后才确认消费。
 *
 * <p><b>模板分两处</b>：
 * <ul>
 *   <li>主模板单独持有，不参与位置编号；</li>
 *   <li>其余模板放进 {@link TemplateTable}：位置键 {@code tag:序号} 按出现顺序编号，
 *       有 id 的再加一个 {@code @id} 别名指向同一个模板；别名不占位置，
 *       也不打断同 tag 的序号连续性。</li>
 * </ul>
 *
 * <p>订阅归属同一文件节点的发布来源，新旧快照沿用该来源的注册表；各快照的数据仍不可变。
 * import／挂载关系、模板内容／库结构、CSS 模块／来源清单、Lua／事件源码或参数名单
 * 任一项变化，均在完整产物成功发布后通知。参数名单变化即使不推进四个模块戳也须通知。
 * 编译候选、失败结果和完全等价的重复发布不通知；单个 CSS 容器重载由它自己的通知覆盖。
 * 回调只计算受影响的 Root／Node 并登记结构、样式或值重载，不缓存文件数据、不直接改树。
 */
public interface CompiledFile {

    /** 源文件路径，也是主模板的路径键。 */
    String path();

    /** 成功采用的五模块输入特征；参数名单单独比较，不混入 Lua 源码。 */
    FileFeatures features();

    /**
     * 此成功快照明确开放给 HTML 调用方的业务字段名，只读、无 null，保留 Lua 大小写。
     * 未声明 {@code <parameters>} 时为空，不以全部 Lua 业务字段作为回退。
     * 名单只负责授权，默认值与实际数据仍由 Lua 代码页和 Ref 值节点管理。
     * 装配时按 HTML 属性名规则匹配名单，再复用现有受控字段绑定。
     * 名单变化须发布新快照，但单独变化不推进 import／tree／css／lua 模块戳。
     */
    default Set<String> parameterKeys() { return Set.of(); }

    /** import 声明与文件挂载输入的版本，内容等价时保持不变。 */
    Stamp importStamp();

    /**
     * 文件树版本：模板表的结构发生变化并成功发布时推进。
     *
     * <p>单个模板的内容版本由 {@link CompiledTree#stamp()} 单独表达；本戳只覆盖
     * 文件树层面的增删与结构变化，内容等价的重编译不推进。
     */
    Stamp treeStamp();

    /** CSS 规则版本：样式重编译成功并发布后推进。 */
    Stamp cssStamp();

    /** lua 代码版本：{@code <lua>} 模块或事件源码变化后重新编译成功时推进。 */
    Stamp luaStamp();

    /** 主模板，不为 null。 */
    CompiledTree mainTemplate();

    /** 单键查询，空串取主模板；实现可直接读取内部模板表，避免为一次查询复制整表。 */
    CompiledTree template(String key);

    /**
     * 模板位置表：有序位置键、id 别名与模板。
     *
     * <p>位置键为 {@code tag:序号}，序号是该 tag 在文件内的出现顺序，同 tag 连续；
     * 有 id 的模板额外以 {@code @id} 作为别名指向同一个模板，不占位置序号。
     * 跨版本复用按位置键做内容匹配；插入/删除导致序号漂移时，由文件节点推进
     * 该 tag 的库版本，不由本表表达。
     */
    TemplateTable<String, CompiledTree> templates();

    /** 本文件 Lua 原文及依次追加的事件函数，与 {@link #luaInput()} 的 source() 是同一份文本。 */
    String luaSource();

    /**
     * 提交给 Lua 文件装载方的静态输入。只保留 {@link HtmlImport.Kind#LUA} 的原始路径与别名，
     * 不把 CSS 或 HTML 子页面作为 Lua 导入。读取快照不创建运行库、代码页或 Ref。
     */
    LuaFileDetail.Source luaInput();

    /** 查询目标运行库中已装载的本文件代码页。尚未装载时返回 null，不触发读取或编译。 */
    LuaCodePage codePage(LuaRuntime runtime);

    /**
     * CSS 规则容器列表，只读、有序、无 null；无样式时为空列表。
     *
     * <p>与 Root 生成时持有的引用是<b>同一批容器对象</b>，共享而非拷贝：容器身份
     * 稳定，样式更新时整批替换容器内部的规则并推进各自的 {@link CssRuleList#stamp()}。
     * 来源清单不变时保留列表；import 增删或顺序变化时发布新列表，不伪造旧来源。
     */
    List<CssRuleList> cssLists();

    /** 按注入顺序排列的不可变事件列表，按声明身份去重。元素与对应模板节点持有的对象相同。 */
    List<LuaEventSource> eventSources();

    /**
     * 登记本文件来源的更新回调；只登记，调用方须强持有返回的身份证。
     * 通知及 token.get() 均取得该来源最新成功发布的快照，不固定返回登记时的旧快照。
     * 模板增删、别名／位置变化和 CSS 来源顺序变化均在文件通知范围内。
     * 文件来源移除时通知一次 null，此后 get 返回 null；同路径新建文件不复活旧来源。
     * 注册、取数及广播在来源所属线程串行执行，不跨文件节点共享注册表。
     *
     * @param listener 文件发布后的处理函数，非 null
     * @return 可主动读取最新文件产物的订阅凭证，非 null
     * @throws NullPointerException listener 为 null
     * @throws IllegalStateException 访问线程错误或来源已移除
     */
    NotificationToken<CompiledFile> subscribe(Consumer<? super CompiledFile> listener);

    /**
     * 通知本发布来源最新的成功快照，移除发布使用 null；不会原地修改本快照或推进模块戳。
     * 经旧快照调用仍委托同一来源，不能把旧数据重新发布为当前数据。
     * 广播在文件图内部提交完成并退出其锁后进行；回调只登记重载，不同步改树或重入文件装载。
     * 新增订阅下一轮参与，同一来源禁止重入，异常规则同弱引用注册表；通知失败不回滚发布。
     * 移除通知后停止接受新订阅及广播。
     *
     * @throws IllegalStateException 线程错误、来源已移除或同一来源正在广播
     * @throws RuntimeException 回调失败，在其他有效项尝试后汇总抛出；Error 立即传播
     * @see WeakNotificationRegistry#notifySubscribers(Object)
     */
    void notifySubscribers();
}
