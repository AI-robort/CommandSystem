package org.blackhuhu.commandsystem.api.database.lua_code_library;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/**
 * 一次实例化产生的私有值树和调用入口。每个 Ref 独立持有文件网入口，复用所属库的编译版本。
 * 同一 Ref 的外部调用按提交顺序逐帧执行。不同 Ref 可并行计算私有数据，页级共享状态由后端协调。
 */
public interface LuaRef extends AutoCloseable {
    /** 本库内的持久标识。新建时分配，读档时沿用，与当前运行的编号和地址无关。 */
    UUID refKey();

    /** 本库存活期内的本地编号，清理后可复用。 */
    int id();

    /** 含本次实例身份的完整地址，供 {@link LuaCodeLibrary#ref(String)} 查找，不能作为权限凭据。 */
    String address();

    /** 本 Ref 引用的稳定根模板。模板的最新版本可能领先于本 Ref。 */
    LuaInstance rootInstance();

    /** 当前私有值树的根。根的 codeStamp 标识已采纳的版本，读取本身不触发更新。 */
    ValueNode rootValue();

    /**
     * 在本 Ref 的安全执行边界取得独立的私有数据快照，不触发更新，也不改变运行中的调用。
     * 同步保存整个库时使用 {@link LuaCodeLibrary#snapshot()}，避免分次读取期间调用状态发生变化。
     *
     * @throws IllegalStateException Ref 已清理或字段不能无损保存，错误须标明节点路径和字段名
     */
    Snapshot snapshot();

    /**
     * 调用根节点导出的函数，语义同 {@link #call(ValueNode, String, DataValue...)}。
     * 函数名按字面匹配，参数按位置传入，不额外注入 self 或环境表。
     */
    Frame call(String function, DataValue... args);

    /**
     * 创建调用帧并交给本端 Lua 后端调度。接受调用时固定原始请求 {@link Invocation}，
     * 在帧可执行之前将其登记到所属库。提交时复制参数序列，显式空值表示 Lua nil，
     * 不能省略中间或末尾的 nil。禁止传入 Java null 或静默丢弃没有 Lua 转换器的参数。
     *
     * <p>在允许的帧间边界先检查更新。编译失败时可继续调用仍在发布的当前版本。
     * 若新版已发布但本 Ref 无法迁移，拒绝本次提交，不能再按旧戳创建帧。帧固定所选版本图、
     * 值树和目标节点，挂起后恢复时沿用原绑定。不能只按模板定位目标，也不复制整棵业务值树。
     * 若更新替换了节点，只能跟随同一导入路径上保留了原业务表和模板的节点。
     *
     * @throws IllegalArgumentException 目标不属于本 Ref、目标已失效、函数不存在或参数无效
     * @throws IllegalStateException Ref 已开始关闭、值树迁移失败或后端无法接受调用
     */
    Frame call(ValueNode target, String function, DataValue... args);

    /**
     * 在帧间边界检查根页，并将本 Ref 已选版本与页的已发布版本比较。其他 Ref 已刷新过页时，
     * 本 Ref 仍须独立跟进。按父节点、导入别名和目标模板匹配旧节点，保留匹配的私有表。
     * 只补新增且尚无值的默认字段，不恢复主动置 nil 的旧字段。新增或改指其他页的分支独立初始化。
     *
     * <p>准备成功后一起替换版本戳和树结构。失败保留原树和私有数据以便重试，不保留旧版可执行代码。
     * 空闲 Ref 可以跨过多次更新，依据原有字段声明和当前模板直接迁移，无须逐版重放。
     *
     * @throws IllegalStateException Ref 已开始关闭或当前执行位置不允许切换版本
     */
    LuaCodeLibrary.UpdateResult checkUpdate();

    /** 最近一次跟进版本失败的原因，成功检查后清空。 */
    Optional<Throwable> updateError();

    /** 已拒绝新调用，等待在途帧结束和资源清理。 */
    boolean isClosing();

    /** 已注销并归还文件入口，不能再提交调用或访问私有值。 */
    boolean isClosed();

    /**
     * 非阻塞、幂等地请求平滑关闭。立即拒绝新调用，已接受的帧可继续执行。
     * 最后一帧结束后注销地址并归还一次文件入口。需要取消在途帧时使用 {@link LuaCodeLibrary#destroy}。
     */
    @Override
    void close();

    /** 单个 Ref 的不可变存档。不持有运行时对象、闭包、版本戳、监听或调用帧。 */
    interface Snapshot {
        /** 与 {@link LuaRef#refKey()} 以及引用该 Ref 的 {@link Invocation#refKey()} 一致。 */
        UUID refKey();

        /** 根节点的 {@link ValueSnapshot#path()} 即创建此 Ref 的文件入口。 */
        ValueSnapshot root();
    }

    /**
     * 一条具体导入路径上的私有数据。即使两条路径指向同一代码页，也要分别保存和恢复。
     * 只包含业务字段，顶层和函数内的 {@code local} 均不写入。
     */
    interface ValueSnapshot {
        /** 本节点对应的文件网路径，保留资源或归档来源，磁盘路径相对于本端文件根。 */
        String path();

        /**
         * 字段按字面键保存在 {@link DataObject#values()} 中，字段名里的点不拆分。
         * 已声明但值为 nil 的字段也要写入显式空值。读档时保留它们，只为缺失的新字段补默认值。
         */
        DataObject values();

        /** 按 import 别名索引的只读子树。叶子节点返回空映射。 */
        Map<String, ValueSnapshot> children();
    }

    /**
     * 私有值树中一次具体的导入。若 A 经 B 和 C 分别导入 D，两处 D 共享同一编译版本，
     * 各自拥有独立的值节点和业务表。节点的版本戳与子节点映射固定，业务值可在执行中变化。
     * 私有表及长期回调不能持有旧版裸闭包，跨帧函数引用须按节点和函数名重新定位。
     *
     * <p>只允许在后端为本 Ref 安排的帧间操作中，或当前正在执行的本 Ref 帧内直接读写。
     * 帧间操作使用当前树，帧内操作使用该帧捕获的树。旧节点不能用于访问新树中的同名分支。
     * 不属于当前树、执行位置不符或 Ref 已清理时，读写抛出 {@link IllegalStateException}。
     * 字段名按字面匹配，访问导入分支须先通过 {@link #children()} 选定节点。
     * 只交换可由本端编解码器转换的值，不能转换时明确报错，不把函数或运行中的协程当作 nil。
     */
    interface ValueNode {
        /** 所属 Ref。相同模板的不同值节点可以属于同一个 Ref。 */
        LuaRef ownerRef();

        /** 对应的稳定模板。其当前版本可能已更新，不能用它替代帧捕获的版本。 */
        LuaInstance instance();

        /** 本节点已采纳的代码版本戳，只记录身份，不持有历史版本图。 */
        Stamp codeStamp();

        /** 导入别名到具体子值节点的只读映射，与本节点的版本对应。 */
        Map<String, ValueNode> children();

        /** 本节点私有数据的只读版本戳。实际值改变才推进，与代码版本无关。 */
        Stamp valueStamp();

        /** 只读取本节点的字面字段，不向函数表或导入表回退。缺失字段返回表示 nil 的显式空值。 */
        DataValue read(String key);

        /**
         * 同一次读取中持续监听该字段。调用方强持有标记，节点弱引用，置净不取消监听。
         * 更新时监听跟随保留的业务表，字段变化或原分支被移除时置脏。传 null 等同于普通读取。
         */
        DataValue read(String key, DirtyMarkTransfer dirty);

        /** 写入本节点私有字段，显式空值表示赋 nil，禁止 Java null。Java 与脚本写入遵循相同的版本和通知规则。 */
        void write(String key, DataValue value);
    }

    /**
     * 一次调用最初提交的不可变数据，供读档后从函数入口重新调用。
     * 只包含可存档的值，不引用 Ref、值节点、函数闭包、代码版本或执行现场。
     * 调用过程中即使进入其他函数或修改了参数表，保存的仍是最初提交的入口和实参。
     */
    interface Invocation {
        /** 每次独立提交的标识。读档重跑沿用它，便于业务识别已经生效的操作。 */
        UUID callId();

        /** 提交时所属 Ref 的 {@link LuaRef#refKey()}，用于关联同一份存档里的私有值树。 */
        UUID refKey();

        /** 创建 Ref 的文件网入口路径，磁盘路径相对于本端文件根。 */
        String rootPath();

        /** 从根到目标节点依次经过的 import 别名，只读。调用根函数时为空。 */
        List<String> aliases();

        /** 目标节点上的函数名，按字面匹配。 */
        String function();

        /** 提交时的有序实参快照，保留全部 nil 的位置和实际参数个数。 */
        List<DataValue> arguments();
    }

    /** 一次已接收调用的句柄。排队时尚未创建协程，挂起时保留现场，跨存档只保留原调用请求。 */
    interface Frame {
        /** 产生本帧的原始调用请求。 */
        Invocation invocation();

        /**
         * 提交时绑定的具体值节点。执行现场清理后解除目标和整张执行版本图的引用。
         * @throws IllegalStateException 帧已完成清理
         */
        ValueNode target();

        /**
         * 按实际返回顺序交付不可变快照。无返回值为空列表，返回一个 nil 则为一个显式空值。
         * 执行、结果转换失败或调用被取消时异常完成，不交付部分结果。
         * 完成后的结果和诊断均须脱离执行现场，保留本对象或结果不能阻止旧版本回收。
         */
        CompletionStage<List<DataValue>> results();
    }
}
