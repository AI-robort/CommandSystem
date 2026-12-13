package org.blackhuhu.commandsystem.api.sub_system.html.tree;

import org.blackhuhu.commandsystem.api.sub_system.html.css.CssIdentity;
import org.blackhuhu.commandsystem.api.sub_system.html.layout.LayoutTarget;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.ChildBoxes;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.box.RenderBox;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.data.ValueSource;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.event.EventMethod;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.render.RenderSlot;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 一个树版本内的节点。每个节点独立持有解析后的有效样式、状态、相对几何、
 * 绘制槽和事件绑定。无状态的绘制方法由多个节点共享。
 *
 * <p>同一逻辑节点可以有同时存活的多个版本视图。新旧视图共享身份和未变化的不可变数据，
 * 分别读取本版的结构、几何、值和事件绑定。新输入和动画变化登记给下一批。
 */
public interface RenderNode extends ChildBoxes {
    /**
     * 逻辑节点的只读身份。用 {@code ==} 比较，不携带版本数据、父链、页面或 Lua 入口。
     * 同一作用域内两个匹配键相同的节点也各有自己的身份。已移除节点的身份不得重新分配。
     */
    interface Identity {}

    /**
     * 返回本节点的稳定身份。兼容匹配后，基准视图、候选视图和发布后的新视图返回同一对象。
     * 修改内容、样式、几何、激活状态或在同一父节点下重排时保留身份及相容的组件私有状态。
     * 新增、删除后重建、跨父级或跨作用域的节点取得新身份。
     */
    Identity identity();

    /** 解析声明的只读快照，键小写；不是运行期值仓，也不因事件写值而重灌默认值。 */
    Map<String, String> attrs();

    /** 本版节点数据及有效样式的冻结读取口，不访问后台正在修改的数据仓。 */
    Map<String, ValueSource.Snapshot> data();

    /** 当前激活状态，只读、无 null，可同时包含多个状态，永远不含 DEFAULT。 */
    Set<NodeState> states();

    /** CSS 身份，不为 null；由既有 CSS 接口表达匹配上下文，不据此暴露 Root。 */
    CssIdentity cssIdentity();

    /** 供同级匹配使用。键相等不能代替 {@link #identity()} 的引用比较。 */
    NodeKey matchKey();

    /** 全部直接子盒的只读有序列表，包含本作用域节点与子作用域落点。 */
    @Override
    List<RenderBox> children();

    /** 从统一子盒列表派生的本作用域直接子节点快照，不包含子作用域落点。 */
    List<RenderNode> childNodes();

    /**
     * 带激活条件的渲染值表，只读、有序、无 null；没有绘制项时为空表。
     * 更新时确定模板与 CSS 同键的归属、优先级、条件次序和共享方法引用。
     * 绘制逐项判断 condition，未激活则跳过，不取值、不重排、不构造 RenderPass。
     */
    List<RenderSlot> slots();

    /** 事件键到打包方法的只读表，事件与渲染项分开；未绑定事件不调用。 */
    Map<String, EventMethod> events();

    /**
     * 由本次构建独占的写入口。取得入口、只读访问、同值写入都不复制节点数据。
     * 属性、有效样式、值快照、状态、绘制槽、事件绑定、几何和子级顺序分别按需分离。
     * 首次实际改变某一项时，只为该项及必要的容器或路径建立候选副本。
     * 同一批次的后续写入复用已分离的部分，其他项沿用原引用。封存或撤销后拒绝写入。
     */
    interface Draft extends RenderNode, LayoutTarget {
        /**
         * 更新时采纳本批输入状态。必须防御复制，不接收 DEFAULT 或 null。
         * 只影响绘制的状态变化复用槽绑定和几何，影响尺寸的变化须进入排布帧。
         */
        void setStates(Set<NodeState> states);
    }
}
