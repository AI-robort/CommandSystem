package org.blackhuhu.commandsystem.api.sub_system.html.tree.update;

import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderNode;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.RenderRoot;

import java.util.List;

/**
 * 一个页面的三级重载森林，只记录受影响的 Root／Node、等级及待处理批次，不缓存来源数据。
 *
 * <p>文件、模板、CSS、Lua 值等来源的通知先计算受影响目标，再登记到本森林。
 * CSS 变化须覆盖其全部生效范围，含受继承或祖先／兄弟选择条件影响的节点及相关子 Root；
 * import／模板变化须包含受影响的结构边界。需要数据同步的尺寸、节点状态和动画等外部变化也经同一入口登记。
 * 计算影响时固定一次已发布视图，使用后及时归还。通知回调不改树、不复制来源数据、不创建更新帧。
 *
 * <p>根目标按 {@link RenderRoot#identity()} 去重，节点目标按所属作用域身份和
 * {@link RenderNode#identity()} 的组合去重。比较身份对象的引用，只保留最高等级。
 * 版本视图对象、构建编号、tag、id 和位置键都不能代替逻辑身份。
 * 祖先与后代各自的工作均保留，父结构重载不能无条件抹去复用后代的样式／值更新。
 * 森林边连接最近的已登记祖先，不复制无变化的完整树；遍历仅枚举实际登记的目标。
 *
 * <p>待处理标记与执行中批次分开。跨线程登记及待处理状态查询由实现保护，
 * 页面协调方在后台取得批次，成功切换后才确认。失败、取消或候选过期时退回仍有效的工作。
 * 登记和交接不得持有阻塞渲染的长锁。页面切换后，待处理目标只跟随同一逻辑实例迁移。
 * 执行中到达的通知进入下一批，任何完成或失败处理均不得清除这些新标记。
 * 登记时只保留身份，不延长旧视图的寿命。发布后在新树中重新定位存活身份，
 * 已删除目标的标记直接失效，不能转给相同位置的新实例。
 */
public interface ReloadForest {

    /** 本批定位目标使用的页面入口。首次装载使用初始候选根，后续使用固定的基准版本。 */
    RenderRoot root();

    /** 待处理区是否为空，不包含已取走的执行中批次。可据此判断是否需要更新。 */
    boolean isEmpty();

    /** 待处理区按目标身份去重后的数量，不计算结构重载内部可能创建的新节点。 */
    int size();

    /** 是否已有尚未确认或退回的批次；同一页面不能同时执行两个更新批次。 */
    boolean updating();

    /**
     * 登记一个作用域的 STRUCTURE 重载，不立即修改该 Root 或其节点。
     * 用于首次装载、模板／import 关系或作用域成员变化；重复登记合并。
     * 已关闭且退出本页的旧 Root 忽略，其他页面的 Root 拒绝。
     *
     * @param root 本页面内受影响的作用域，非 null
     * @throws NullPointerException root 为 null
     * @throws IllegalArgumentException root 属于其他页面
     */
    void markRoot(RenderRoot root);

    /**
     * 登记所属作用域内的具体节点，同一节点的多次登记按最高等级合并。
     * 只登记该目标，不自动把任意后代当作受影响节点；范围传播由变化发布方依据依赖计算。
     * 已释放／撤下的旧目标忽略，归属错误或跨页面目标拒绝。
     *
     * @param owner 节点所属作用域，非 null，由装配关系提供，不要求 Node 反向持有 Root
     * @param node 受影响节点，非 null
     * @param level 本次需要的处理等级，非 null
     * @throws NullPointerException 任一参数为 null
     * @throws IllegalArgumentException 目标归属错误或不属于本页面
     */
    void markNode(RenderRoot owner, RenderNode node, ReloadLevel level);

    /**
     * 原子取走当前待处理工作，生成本次固定的重载森林批次；没有有效目标时返回 null。
     * 非空批次交由更新帧同步。仅排布约束变化时无需制造结构重载目标。
     * 批次不复制文件、CSS、Lua 或节点数据。
     * 清理失效目标并按已发布树确定祖先关系；后续新通知进入新的待处理区。
     *
     * @return 不可变的目标／等级批次，或没有工作时的 null
     * @throws IllegalStateException 已有执行中的批次或当前调用方不持有构建权限
     */
    Batch begin();

    /**
     * 仅由页面缓冲区在整页切换成功时确认本批。后台封存候选不能提前确认。
     * 消费者戳由成功处理的实际读取版本更新；本方法不推进来源戳，也不清除下一批标记。
     *
     * @param batch 本森林当前执行中的批次，非 null
     * @throws IllegalStateException 批次身份、状态或所属任务不符
     */
    void complete(Batch batch);

    /**
     * 本批失败时退回尚存目标，与新到标记按最高等级合并，随后结束本批。
     * 丢弃候选及暂存的检查点，继续显示当前树。首次加载失败时由页面显示错误并允许重试。
     *
     * @param batch 本森林当前执行中的批次，非 null
     * @throws IllegalStateException 批次身份、状态或所属任务不符
     */
    void retry(Batch batch);

    /** 一个已取走的工作批次；仅为调度元数据，不是来源数据快照。 */
    interface Batch {
        /** 所属森林，用于成功确认或失败退回。 */
        ReloadForest forest();

        /** 没有其他已登记祖先的入口项，只读、有序、无 null；按树中的祖先及兄弟关系遍历。 */
        List<Entry> roots();

        /** 本批全部入口及后代项的总数量。 */
        int size();
    }

    /** 森林中的实际重载目标，不为连接路径额外插入无变化节点。 */
    interface Entry {
        /** 所属作用域的稳定身份。当 node 为 null 时，本项就是该作用域的结构重载。 */
        RenderRoot.Identity owner();

        /** 节点的稳定身份，可交给所属候选作用域的 editNode。null 仅用于作用域结构重载。 */
        RenderNode.Identity node();

        /** 本批为该目标合并后的最高等级。 */
        ReloadLevel level();

        /** 最近的已登记后代，只读、有序、无 null；可跨明确的子 Root 挂载边界。 */
        List<Entry> children();
    }
}
