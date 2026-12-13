package org.blackhuhu.commandsystem.api.sub_system.html.tree.data;

import org.blackhuhu.commandsystem.api.sub_system.html.file.scope.CompiledTree;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderNode;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderRoot;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

/**
 * Root 私有的结构监听，记录声明宿主；条件从未成立也保留监听和宿主落点。
 * 来源变化先登记宿主所属的结构重载目标，更新帧处理该范围时比较来源版本并执行 update。
 * 通知回调不直接展开或收缩结构，未变化监听不因整页绘制而重复执行。
 * 宿主的逻辑身份、声明和来源均未变时沿用原订阅，不能因创建候选视图而重复登记。
 * 候选绑定不能改写当前树。仅在所有版本退出后才释放不再使用的订阅。
 */
public interface NodeWatch extends AutoCloseable {

    /** 当前作用域内唯一的监听键；须区分同匹配键的重复宿主，不以 NodeKey 单独充当身份。 */
    String key();

    /** 运行期宿主，不为 null；仅在节点装载后读取，不是展开出的子 Root。 */
    RenderNode host();

    /** 监听的粗粒度来源，不为 null；版本变化只表示需要核对，不保证结构必然变化。 */
    ValueSource source();

    /** 上次成功处理实际采用的来源版本，只读、不为 null；失败不采纳。 */
    Stamp applied();

    /**
     * 更新阶段执行声明行为并同步宿主引用落点，随后由父 Root 统一匹配实际子 Root；不得从绘制或版本查询触发。
     * 暂存实际读取的来源版本，整页发布时确认。异常传播给更新入口，不提交未完成的检查点。
     */
    void update();

    /** 匹配子 Root 后、进入其数据遍历前同步实例输入；每批调用，不接管子 Root 生命周期。 */
    default void bindRoot(RenderRoot child) {}

    /** 幂等释放监听私有资源，不关闭所属 Root 的 Ref 或可复用的共享模板。 */
    @Override
    default void close() {}

    /** 可共享的静态工厂；每个实际作用域创建私有监听，未变化的实例不反复调用工厂。 */
    @FunctionalInterface
    interface Factory {
        NodeWatch create(RenderRoot root, CompiledTree.Node host);
    }
}
