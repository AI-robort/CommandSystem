package org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataValue;
import org.blackhuhu.commandsystem.api.sub_system.file_web.WebNode;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaFrame;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_runtime.LuaRuntime;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_value.ValueContainer;
import org.squiddev.cobalt.LuaTable;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * LuaRef —— 一次实例化的身份和私有值节点树。
 *
 * <pre>
 * LuaRef
 *   ├── rootInstance()：共享根模板查找入口
 *   ├── version()：当前所选根编译版本
 *   └── rootValue()：私有 LuaValueTable 根节点
 *         ├── instance / valueTable / wiringTable
 *         └── children：每条接线分别展开的子值节点
 * </pre>
 *
 * <p>root.b.d 与 root.c.d 复用 D 的 Instance 和函数，但各有自己的值节点及业务表。
 * 同一父节点不同别名引用同页也各自独立，不能按 Instance 合并状态。
 * 不因创建 Ref 或值节点而复制共享 Instance、env 或函数主体。
 *
 * <p>脚本按普通参数调用，不注入 self/env。跨页方法入口保留具体值节点，
 * 实际调用时入栈重接 env，返回后恢复，挂起时保留逻辑层级。
 * 表或方法的读取不改变栈；跨 Ref 调用排队为另一个帧，不就地重入。
 *
 * <p>热更新保留匹配节点的业务表和键值，允许替换树拓扑对象。
 * 新调用使用新版编译图与状态树，旧帧持有原图和原树。
 * 跨帧回调须携带 Ref、具体值节点和版本快照，不能只保存裸闭包。
 * 同一 Ref 的调用按接收顺序执行，前一帧挂起时仍保留队首位置。
 * 不同 Ref 可并行。Ref 隶属于代码库，任一空闲线程均可恢复其帧。
 * Lua 对象仅由当前独占本 Ref 的片段或所属库的安全边界操作访问。
 */
public interface LuaRef extends AutoCloseable {

    /** 库内持久标识。读档沿用此键，重新分配运行期 id、指纹和地址。 */
    UUID refKey();

    /**
     * 在安全边界取得私有值树快照。仅保留与文件入口关联的持久状态。
     * @return 包含根路径、各导入分支数据和关闭状态的不可变快照
     * @throws IllegalStateException 临时实例、已清理或字段不能无损保存
     */
    Snapshot snapshot();

    /** 单个持久实例的快照，不能持有 VM、闭包、帧或监听器。 */
    interface Snapshot {
        UUID refKey();
        ValueSnapshot root();

        /** 正在平滑关闭的实例只恢复已接收的调用，清空积压后注销。 */
        boolean closing();
    }

    /** 私有值树按导入路径展开，同一页经不同路径出现时分别保存。 */
    interface ValueSnapshot {
        /** 本节点的规范文件网路径，根节点即 Lua 入口路径。 */
        String path();

        /** 业务字段快照，显式 nil 与缺失字段分别保存。 */
        DataObject values();

        /** 导入别名到子节点的只读映射。 */
        Map<String, ValueSnapshot> children();
    }

    /** 一次调用最初提交的数据，不持有运行期对象或中途改写过的 Lua 参数表。 */
    interface Invocation {
        /** 重跑时沿用，同一调用中的多次等待仍使用独立的等待键。 */
        UUID callId();
        UUID refKey();
        String rootPath();

        /** 根到目标节点的导入别名，调用根方法时为空。 */
        List<String> aliases();

        String function();

        /** 由值转换层在提交时生成的有序快照，保留参数个数及中间和末尾的显式 nil。 */
        List<DataValue> arguments();
    }

    /** 对外实例 id，对象被 GC 后可复用，不参与值路由。 */
    int id();

    /** 一生不变的指纹，用于区分复用 id 后的新旧 Ref。 */
    String fingerprint();

    /** 指纹@id 地址，只在所属 Runtime 会话内解释，不是权限凭据。 */
    String address();

    /** 根实例查找入口，返回稳定共享根 Instance，非 null。 */
    LuaInstance rootInstance();

    /** 所属代码库，终身固定。跨线程恢复不改变账号库或权限。 */
    LuaCodeLibrary library();

    /** 所属运行环境，终身固定。 */
    LuaRuntime runtime();

    /** 唯一物理入口节点；手动预装载页创建的 Ref 返回 null。 */
    WebNode<?> rootNode();

    /** 本 Ref 当前所选根编译版本，非 null。 */
    LuaInstance.Version version();

    /**
     * 本 Ref 当前私有状态树根，非 null。
     * 更新可更换拓扑节点，匹配业务表身份不变；旧帧保留原根及子节点。
     */
    LuaValueTable rootValue();

    /** 当前根版本的共享 env，Java 私有状态读写使用 value/env 方法。 */
    LuaTable env();

    /** 是否已销毁；销毁后不能读写状态或提交新调用。 */
    boolean isDestroyed();

    /** 是否已请求关闭但尚未完成清理；可从任意线程读取。 */
    boolean isClosing();

    /** 是否已注销且全部帧上下文和文件持有均已清理；可从任意线程读取。 */
    boolean isClosed();

    /** 最近一次刷新失败的诊断，之后成功检查时清除。 */
    Throwable updateError();

    /** rawget 根节点业务表，缺失返回空容器，不走代码或接线回退。 */
    ValueContainer value(String key);

    /**
     * rawget 指定路径节点的业务表，缺失返回空容器。
     * target 须属于本 Ref 当前树；旧拓扑节点可通过当前树仍使用的同一业务表对象
     * 和同一 Instance 定位到新节点，不能只按 Instance 找目标。
     */
    ValueContainer value(LuaValueTable target, String key);

    /**
     * 按点分路径写入本 Ref 的私有业务数据，空容器表示 nil。
     *
     * <p>最后一段是字段名，前面的各段是从根节点逐级访问的导入别名；
     * 单段路径直接写根节点，不将普通业务表字段解释为导入路径。
     * 路径依据本 Ref 当前已选编译版本及其私有值树解析，不自动检查或采纳新版本。
     * 所有路径段必须非空，中间别名必须存在，不自动创建接线。
     *
     * <p>必须在所属 Lua 线程调用，不改变执行中的共享 env 路由。
     * 通过受控写入自动推进实际受影响业务节点的数据戳；相同值不推进。
     * 字段名本身含点时，使用 env(target, key, value) 按字面键写入。
     *
     * @param path 非 null 的字段路径，例如 var、import1.var 或 import1.import2.var
     * @param value 非 null 的值容器，nil 使用 ValueContainer.nil()
     * @throws IllegalArgumentException 路径含空段或中间导入路径不存在
     */
    void env(String path, ValueContainer value);

    /** rawset 指定节点业务表，key 为字面字段名、不解析点；目标校验规则同 value(target, key)。 */
    void env(LuaValueTable target, String key, ValueContainer value);

    /**
     * 非阻塞、幂等地请求平滑关闭，可从任意线程调用。
     * 立即拒绝新帧，已有帧继续运行；最后一帧释放协程上下文后在 Lua 线程注销本 Ref。
     * 不关闭所属 Runtime，不提前归还编号。已有帧永久等待时需通过 runtime().destroy(this) 强制取消。
     */
    @Override
    void close();

    /**
     * 调用根值节点的方法，普通参数传递，具体语义同指定目标的入口。
     *
     * @param function 单个非空函数名，不自动解析点分路径
     * @param args 全部实参，不注入 self/env
     * @return 已提交的新帧，非 null
     */
    LuaFrame call(String function, ValueContainer... args);

    /**
     * 调用具体路径节点的方法并排队为新帧，不能仅传一个有多个出现位置的 Instance。
     *
     * <p>帧间边界先检查更新，再按具体节点定位目标，规则同 value(target, key)。
     * 运行中宿主方法排队时使用已选版本，不在当前片段内发布共享代码。
     * 依据已发布的入口和接线检查目标，不能为提交请求而激活共享 env 或并发读取正在写入的业务表。
     *
     * <p>接收时登记稳定调用 ID、函数、参数快照、目标节点、状态树和版本图。
     * 在取得执行资格前不创建协程。函数或参数无效及容量不足在接收前报告。
     * 调用不就地重入其他帧，执行期错误由返回的帧记录。等待或切换线程不重新调用入口。
     * 外部线程只能提交独立参数快照，不得读取正在执行的值表。
     *
     * @param target 当前状态树中的具体节点，非 null
     * @param function 单个非空函数名
     * @param args 全部 Lua 实参，空容器表示 nil
     * @return 已提交的新帧，非 null
     * @throws IllegalStateException Ref 正在关闭、已关闭、已销毁或本端未完成请求达到上限
     * @throws IllegalArgumentException 目标无效或结果不是函数
     */
    LuaFrame call(LuaValueTable target, String function, ValueContainer... args);

    /**
     * 帧间边界检查共享代码更新，准备新状态树拓扑和节点版本快照。
     *
     * <p>页未变化也须检查本 Ref 是否已跟进。状态按父节点对应关系、别名和目标
     * Instance 匹配，不能按 Instance 合并不同出现位置。匹配节点复用原业务表，
     * 只补首次声明且业务表中不存在的默认字段，不覆盖已有值；旧声明字段即使主动置 nil 也不恢复。
     * 新增或改指其他 Instance 的接线创建新状态分支，
     * 每个新节点分别复制默认值。
     *
     * <p>候选树准备成功后统一发布 rootValue、version 和节点版本映射。
     * 不修改旧节点 children 或 wiringTable，旧帧继续持有原树和原编译图。
     * 失败保留本 Ref 原树及数据，不回滚代码页已成功发布的版本。
     *
     * @return 无变化、成功跟进，或失败
     * @throws IllegalStateException Ref 已销毁、线程错误或当前有帧激活
     */
    UpdateResult checkUpdate();
}
