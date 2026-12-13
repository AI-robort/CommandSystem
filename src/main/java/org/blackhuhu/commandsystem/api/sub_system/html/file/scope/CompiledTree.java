package org.blackhuhu.commandsystem.api.sub_system.html.file.scope;

import org.blackhuhu.commandsystem.api.sub_system.html.css.CssRuleList;
import org.blackhuhu.commandsystem.api.sub_system.html.file.component.Component;
import org.blackhuhu.commandsystem.api.sub_system.html.file.ContentFeature;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderRoot;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.NodeKey;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.NodeWatch;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.page.HtmlLua;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_notification.NotificationToken;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_notification.WeakNotificationRegistry;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * CompiledTree —— 一个作用域模板：宿主标签内部抽出来的编译节点树，同时是子 Root 的工厂。
 *
 * <p><b>与宿主的关系</b>：宿主标签（带 {@code scope="id"} 的那个）本身留在父作用域的
 * 节点树里，是父节点的叶子——渲染到宿主这里，父作用域的内容就结束了；宿主
 * {@code <>} 内部的节点被抽出来保存在这里，按树形排列。父作用域画完后，子 Root 才
 * 整层渲染。宿主只持有子 Root 的盒子（{@link RenderRoot#box()}），不持有它的节点。
 *
 * <p><b>键</b>：主模板的键是文件路径，显式内层模板的键是 {@code 路径::@id}（id 小写），
 * 隐式划分点模板的键是 {@code 路径::tag:序号}（同 tag 出现顺序，无 # 前缀）；
 * 分隔符固定为 {@code ::}，文件路径不得包含它。
 * 模板可被多个作用域实例共享，不持有运行期节点、LuaRef 或 css 容器。
 *
 * <p>模板内容变化并随所属文件成功发布后，通知使用此模板的消费者登记受影响目标。
 * 回调不修改 RenderRoot／RenderNode，也不创建更新帧；更新帧再主动取数并按戳同步。
 * 内容等价的模板复用不通知，内层模板独立变化不无条件触发父模板通知。
 * 订阅跟随发布方确认延续的同一模板来源，不能仅凭隐式位置键相同就转移到别的模板。
 */
public interface CompiledTree {

    /**
     * 模板键，同一文件内唯一：
     * <ul>
     *   <li>主模板——文件路径；</li>
     *   <li>显式内层模板——{@code 路径::@id}（id 小写）；</li>
     *   <li>隐式划分点模板——{@code 路径::tag:序号}。</li>
     * </ul>
     *
     * <p>分隔符固定为 {@code ::}，文件路径不得包含它（编译期校验）。隐式键表达
     * “位置”，只在同一份编译产物内有效；跨版本是否命中由装载器按模板版本决定。
     */
    String key();

    /**
     * 模板内容版本，不为 null。
     *
     * <p>重编译后内容等价的复用不推进；只有内容真的变化、或新建模板时才推进。
     * 位置漂移不在这里表达——它由文件节点按 tag 维护的库版本标记。
     */
    Stamp stamp();

    /** 本作用域自己的声明内容特征；内层作用域内容独立匹配，不拖动父模板内容戳。 */
    ContentFeature feature();

    /** 宿主内部的内层节点树，只读、有序、无 null；宿主本身不在其中，无内容时为空列表。 */
    List<Node> nodes();

    /**
     * 登记本模板来源的更新回调；只登记，调用方须强持有返回的身份证。
     * 回调及 token.get() 返回该来源最新成功发布的模板快照，旧快照的 nodes 与 stamp 不变。
     * 模板删除或来源无法继续匹配时通知一次 null，此后 get 返回 null；新模板另建来源。
     * 模板库增删、别名和位置漂移同时由所属 CompiledFile 通知，不靠内容戳冒充库版本。
     * 注册、取数及广播在来源所属线程串行执行。
     *
     * @param listener 模板发布后的处理函数，非 null
     * @return 可主动读取当前模板的订阅凭证，非 null
     * @throws NullPointerException listener 为 null
     * @throws IllegalStateException 访问线程错误或来源已移除
     */
    NotificationToken<CompiledTree> subscribe(Consumer<? super CompiledTree> listener);

    /**
     * 同步通知本来源最新成功模板，移除发布使用 null；不改模板数据或版本，不执行实例重载。
     * 所属文件图完成内部提交并退出其锁后才广播，不能在持文件图锁时执行外部回调。
     * 新旧快照共用来源；候选编译和 newRoot 不触发本通知。回调只登记受影响目标。
     * 同一来源禁止重入，回调内新增订阅下一轮参与，异常与弱引用清理规则同注册表。
     * 通知失败不回滚已发布文件或模板，移除通知后停止接受注册和广播。
     *
     * @throws IllegalStateException 线程错误、来源已移除或同一来源正在广播
     * @throws RuntimeException 回调失败，在其他有效项尝试后汇总抛出；Error 立即传播
     * @see WeakNotificationRegistry#notifySubscribers(Object)
     */
    void notifySubscribers();

    /**
     * 为首次装载、新增或不兼容的作用域创建全新身份和独立的 Lua 绑定。
     * 兼容更新由 {@link org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderTreeBuffer.Pending#forkRoot()}
     * 或 {@link RenderRoot.Draft#editChild} 延续原作用域。普通节点更新不调用本方法。
     *
     * <p>子 Root 的盒子由调用方在装载时挂到宿主上；本方法不接触宿主、不触发布局。
     *
     * @param generation 所属候选批次的构建编号，同一批的子作用域使用相同编号
     * @param lua 由页面载体为本次作用域创建的调用包装对象，成功后交给新 Root 持有
     * @param cssLists 本作用域可用的 css 规则表，只读、无 null；无样式时为空列表
     * @return 尚未交付绘制的候选作用域，不为 null
     */
    RenderRoot.Draft newRoot(long generation, HtmlLua lua, List<CssRuleList> cssLists);

    /**
     * 编译节点：标签对应的组件、{@code <>} 内的数据、子级、事件与作用域信息。
     *
     * <p>数据表键小写、值原样保留；节点结构在编译期固定，装载期不再修改。
     * 事件键对应的 {@link LuaEventSource} 同时登记在文件的源码列表里，代码页生成时
     * 由列表统一拼接。
     */
    interface Node {

        /**
         * 本声明的 tag、id、class 匹配键，不为 null；随编译声明保存，不从模板位置编号推导。
         * 更新时仅在同一逻辑父节点的直接子列表内比较，重复键按候选顺序逐个消费。
         */
        NodeKey matchKey();

        /** 本标签注册的组件，不为 null。 */
        Component component();

        /**
         * 文件内 HTML 导入别名所指向的文件路径，保留相对当前声明文件的语义。
         * 空串表示普通组件；非空时本节点以原标签、id、class 参与匹配和 CSS，
         * 其内容模板用于 slot 投影，被引用文件在装载时创建独立子 Root 和对应的 Lua 调用入口。
         * 路径来自成功编译的依赖声明，不从运行期属性或全局组件注册表反查。
         * 导入声明本身不创建节点，别名不注册到全局组件表。
         */
        default String importPath() { return ""; }

        /** {@code <>} 内解析出的数据，键小写、只读、无 null。 */
        Map<String, String> data();

        /** 子节点，只读、有序、无 null；叶子为空列表。划分点的子级恒为空——内容在内层模板里。 */
        List<Node> children();

        /** 事件键 → 联动 lua 源码；无事件时为空表，只读、无 null。 */
        Map<String, LuaEventSource> events();

        /**
         * 内层模板键：空串表示普通节点；非空表示本节点是划分点，值是该节点的内层模板键。
         *
         * <p>键在编译期算好——显式宿主为 {@code 路径::@id}，slot / import 块等隐式划分点
         * 为 {@code 路径::tag:序号}。结构遍直接用它去模板表查找，不需要再判断节点属于
         * 哪种划分；有分域监听工厂的节点必定是划分点。
         */
        String templateKey();

        /** 当前划分点的内层模板，与 {@link #templateKey()} 对应。普通节点返回 null。 */
        CompiledTree content();

        /**
         * 显式模板 id（小写，来自 {@code scope} 属性）；普通节点与隐式划分点为空串。
         *
         * <p>是否挂载子 Root 以 {@link #templateKey()} 为准，不以本方法判断。
         */
        String scopeId();

        /** 分域键 → 监听工厂；Root 构建时只实例化本模板的工厂，不进入内层模板。 */
        Map<String, NodeWatch.Factory> watchFactories();
    }
}
