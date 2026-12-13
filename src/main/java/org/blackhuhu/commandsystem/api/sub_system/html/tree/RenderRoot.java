package org.blackhuhu.commandsystem.api.sub_system.html.tree;

import org.blackhuhu.commandsystem.api.sub_system.html.css.CssIdentity;
import org.blackhuhu.commandsystem.api.sub_system.html.css.CssRuleList;
import org.blackhuhu.commandsystem.api.sub_system.html.file.scope.CompiledTree;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.ChildBoxes;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderArea;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderBox;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.NodeWatch;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.page.HtmlLua;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.update.ReloadForest;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.util.List;

/**
 * 一个页面版本中的作用域。父侧通过 box() 看见叶子落点，childBoxes() 提供本作用域的内容。
 * 当前树只读，绘制、输入与事件分发使用同一版本的节点、几何、数据及 Lua 入口。
 * 只有 {@link Draft} 能写入候选状态，后台构建不要求绘制线程取得树锁。
 *
 * <p>先画当前作用域的节点，再按 rootList 深度优先画子作用域。命中顺序相反。
 * 节点只沿盒子链访问几何，不能通过父盒取得 Root。
 */
public interface RenderRoot {
    /**
     * 本页面内一个逻辑作用域的身份。按对象引用比较，独立于构建编号、模板和位置。
     * 同一模板展开的不同实例及不同导入路径各有独立身份。
     */
    interface Identity {}

    /**
     * 兼容换版时沿用同一个身份对象和同一个私有 LuaRef。作用域被移除后重建、
     * 来源文件或导入目标不兼容时须创建新的身份和 Ref。
     */
    Identity identity();

    /** 所属页面的构建编号。同一版的入口与全部子作用域共用编号，换版不改变延续的逻辑身份。 */
    long generation();

    /** 本页面共用的三级重载森林，非 null；本 Root 与其全部子作用域返回同一对象。 */
    ReloadForest reloadForest();

    /** 实际构建模板，不为 null；import 时是被引用文件主模板，模板仍由文件节点管理。 */
    CompiledTree template();

    /** 父侧位置模板，入口 Root 为 null；import 时作为 slot 填充来源，不等同于构建模板。 */
    CompiledTree parentTemplate();

    /**
     * 已成功完成同步的构建模板版本，只读、不为 null，只与 template().stamp() 比较。
     * 候选暂存处理时的来源版本，只有整页成功切换后才采纳为消费检查点。
     */
    Stamp templateStamp();

    /** 父侧模板的独立消费检查点，不为 null；入口 Root 不参与该比较。 */
    Stamp parentTemplateStamp();

    /** 文件层提供的模板库结构版本，只读、不为 null；未绑定为 0，不拿模板内容版本代替。 */
    Stamp scopeStamp();

    /** 已处理的模板库结构版本，只与 scopeStamp() 比较，不拿 templateStamp 冒充。 */
    Stamp scopeApplied();

    /**
     * 本作用域唯一的 Lua 调用入口，不直接公开底层 Ref。组件事件、页面方法和导入函数
     * 均由此提交。每个作用域持有一份私有 Ref，普通节点更新不创建 Ref。
     * 两个版本的调用入口允许不同，但兼容时 {@link HtmlLua#sharesRefWith} 必须为 true。
     */
    HtmlLua lua();

    /** 当前认领的父侧引用落点，不为 null、没有子盒；兼容 Root 换宿主时可换为新落点。 */
    RenderBox box();

    /** 本版作用域的节点容器面，版内身份稳定，parent 指向本版的 box()。 */
    ChildBoxes childBoxes();

    /** 顶层节点的只读有序视图，与 childBoxes().children() 是同一批对象。 */
    List<RenderNode> nodes();

    /**
     * 直属子 Root，只读、有序、无 null；按当前节点树中宿主的发现顺序及展开顺序排列。
     * 匹配宿主且来源兼容时延续逻辑实例与私有 Ref，候选独立保存次序和模板关系。
     * 不形成环、不重复挂载，不包含更深后代的扁平副本。
     */
    List<RenderRoot> rootList();

    /** 在同一个父 Root 内的当前次序，入口为 0；移动时重新赋值，不表示全局业务身份。 */
    int order();

    /**
     * 仅供本批更新与排布使用的可写作用域。封存或撤销后所有写入都必须被拒绝。
     * 已发布视图不交付 Draft，也不能借其引用反向修改当前树。
     */
    interface Draft extends RenderRoot, AutoCloseable {
        /**
         * 按逻辑身份取得本作用域的候选节点。重复取得同一目标时继续编辑本批已有结果。
         * 只有实际写入变化才分离相应数据和必要的祖先引用，不能复制未变的兄弟分支。
         * @throws IllegalArgumentException 目标属于其他作用域或已被移除
         * @throws IllegalStateException 候选已经封存或撤销
         */
        RenderNode.Draft editNode(RenderNode.Identity identity);

        /**
         * 按身份取得兼容的直属子作用域，保留原 Ref，不深复制该作用域的节点树。
         * @throws IllegalArgumentException 非直属子作用域，或目标已移除或不再兼容
         * @throws IllegalStateException 候选已经封存或撤销
         */
        Draft editChild(RenderRoot.Identity identity);

        /**
         * 从所属文件取得的 CSS 来源列表，只读、有序、无 null，不另维护长期来源仓库。
         * 各使用位置的消费检查点归更新上下文所有，不改共享 CssRuleList 的生产戳。
         */
        List<CssRuleList> cssLists();

        /**
         * 当前 Root 私有的结构监听，只读、有序、无 null。宿主仍兼容时保留未变监听。
         * 来源通知登记相应结构目标，更新帧处理本批受影响范围时执行，不在通知回调中改树。
         */
        List<NodeWatch> watches();

        /**
         * 更新阶段绑定构建模板与父侧模板，不装载节点、不采纳检查点、不改变实例身份。
         * parentTemplate 对入口为 null；不兼容的 import 或作用域应撤下旧 Root，而不是强接旧 Ref。
         */
        void bindTemplates(CompiledTree template, CompiledTree parentTemplate);

        /**
         * 更新阶段接入本批模板、Lua 调用入口、CSS 来源与结构版本，不自动完成同步或推进消费戳。
         * 调用入口必须来自本页面的同一作用域，与本批模板对应。不得用新建 Ref 覆盖兼容作用域，
         * 也不得在候选构建期间重置共享的 Lua 业务值。来源不兼容时须新建作用域。
         * 双模板关系另由 bindTemplates 同步；cssLists 只是本批来源，不改共享 CSS 的方法与规则。
         */
        void rebind(CompiledTree template, HtmlLua lua, List<CssRuleList> cssLists, Stamp scopeStamp);

        /**
         * 绑定顶层节点的 CSS 父身份和盒子父级。入口 hostIdentity 为 null，hostBox 不为 null。
         * 宿主移动或复用后重新核对；不改内部节点、不反向扩展宿主的 CSS 子列表，不推进版本。
         */
        void bindHost(CssIdentity hostIdentity, RenderBox hostBox);

        /** 父布局写 seam frame，相对宿主画布；null 表示未排布，宽高非负，禁止改写已发布版本。 */
        void setFrame(RenderArea frame);

        /**
         * 排布帧为本候选作用域写入 window 和 canvas，不触发递归排布或绘制。
         * window 相对 seam 内部原点；容器 frame 为 (0, 0, seam.w, seam.h)，
         * 不把 seam 相对宿主的偏移重复写入内部 window。
         */
        void layout(RenderArea window, RenderArea canvas);

        /**
         * 构造失败且尚未移交时，由创建者幂等释放候选独占的监听、调用入口和子作用域。
         * 交给缓冲区后只由缓冲区回收。复用中的私有状态、共享模板与代码页不能提前关闭。
         */
        @Override
        void close();
    }
}
