package org.blackhuhu.commandsystem.api.subsystem.html.render;

import org.blackhuhu.commandsystem.api.gui_vm.OperationFrame;
import org.blackhuhu.commandsystem.api.subsystem.html.file.FileNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.HtmlComponent;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.html.LayoutMethod;
import org.blackhuhu.commandsystem.api.subsystem.html.lua.LuaEmbedding;
import org.blackhuhu.commandsystem.api.subsystem.html.trigger.NodeTriggers;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SequencedMap;

/**
 * 页面实际持有的虚拟节点。每次展开都直接关联声明它的文件节点，独立保存生效参数和区域。
 * 同一文件节点可以没有对应实例，也可以在循环、导入或不同界面中对应多个虚拟节点。
 * 节点的父子关系、数据和区域属于同一份页面快照。虚拟节点本身可作为
 * {@link RenderFunction} 的数据参数传给测量和绘制方法。
 *
 * <p>数据按字段取值。实例字段优先，缺失时读取文件节点的公共渲染参数，显式空值仍占用该键。
 * {@link DataObject#get(String)}、{@link DataObject#values()} 和 {@link RenderValues#get}
 * 读取同一版生效数据。通过 {@link HtmlComponent.OperationNode} 写入的变化只更新本实例
 * 待发布的数据，不能改动已发布的绘制快照或公共数据。
 *
 * <p>渲染函数按整份列表选用。更新帧合并组件固有绘制和生效样式，保留组件固有项，
 * 连同数据和区域一起发布。旧视图继续使用原列表。仅参数变化时可沿用原有函数。
 */
public interface VirtualNode extends DataObject, RenderValues, NodeTriggers {
    /**
     * {@return 本页内的实例标识，与 HTML 的 id 属性无关}
     * 兼容更新和按稳定键重排时保留标识。移除后新建的节点不能接收旧实例的事件。
     */
    long getInstanceId();

    /** {@return 本次展开直接引用的文件节点} 取自本视图所用的文件版本，无需通过路径或 id 重新查找。 */
    FileNode getFileNode();

    /** {@return 当前快照中的父虚拟节点，页面顶层节点返回空} */
    Optional<VirtualNode> getParent();

    /** {@return 按实际展开顺序排列的只读直属子节点列表} 同一循环体的不同展开项各有自己的实例标识。 */
    List<VirtualNode> children();

    /**
     * {@return 本虚拟节点独立持有的只读操作键与 Lua 嵌入对象映射，无绑定时为空}
     * 只有以 {@code :=} 绑定且属性名未在 CSS 表登记的项才属于事件。
     * 操作键保留原始大小写，与 {@link OperationFrame#getKey()} 精确匹配，不增删前缀。
     * 例如 {@code openPanel:="open()"} 的键为 {@code openPanel}，
     * 普通属性 {@code openPanel="open()"} 和已注册的样式绑定 {@code color:="tint"} 均不进入此表。
     */
    Map<String, LuaEmbedding> getOperations();

    /** {@return 按声明顺序排列的只读定时绑定列表} 没有定时项时返回空列表。 */
    List<Timer> getTimers();

    /** {@return 按声明顺序排列的只读条件绑定列表} 没有条件项时返回空列表。 */
    List<Condition> getConditions();

    /** {@return 本实例单独持有的完整只读渲染函数列表} 沿用公共列表时返回空列表。 */
    List<RenderFunction> getActiveRenderMethods();

    /**
     * {@return 本次测量和绘制共用的有序只读渲染函数列表}
     * 优先使用非空的 {@link #getActiveRenderMethods()}，否则直接返回
     * {@link FileNode#getRenderMethods()} 的原列表。每次只执行选中的一份。
     */
    List<RenderFunction> getRenderMethods();

    /** {@return 本实例单独激活的只读排布方法表} 未单独激活时返回空表。 */
    Map<String, LayoutMethod> getActiveLayoutMethods();

    /** {@return 计算本版区域时采用的有序只读排布方法表} 按键优先选用实例方法，缺少时复用公共方法。 */
    SequencedMap<String, LayoutMethod> getLayoutMethods();

    /** {@return 相对父节点内容区的排布区域，页面根节点相对页面原点} 滚动不改写这里的坐标。 */
    RenderArea getArea();

    /** {@return 计入祖先偏移和滚动后的完整屏幕区域，供绘制时定位} */
    RenderArea getScreenArea();

    /** {@return 屏幕区域与有效裁剪范围的交集，使用屏幕坐标} 完全被裁剪时宽或高为零。 */
    RenderArea getVisibleArea();
}
