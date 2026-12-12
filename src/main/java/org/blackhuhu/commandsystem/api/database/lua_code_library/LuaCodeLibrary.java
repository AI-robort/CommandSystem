package org.blackhuhu.commandsystem.api.database.lua_code_library;

import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.database.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.database.file_web.detail_file.LuaFileDetail;
import org.blackhuhu.commandsystem.api.module.Module;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 本端 Lua 代码页和 Ref 的唯一数据库入口。实现类通过 {@link RegisterDatabase} 登记，
 * 业务方通过 {@code database.get(LuaCodeLibrary.KEY, LuaCodeLibrary.class)} 取得当前库。
 * 客户端持有一份，服务端由账号存储各自懒加载。调用方不传账号标识。
 *
 * <p>同一服务端的库共享 {@link FileWeb} 中的源码和依赖关系。编译模板、闭包、
 * 顶层 local、Ref 和未结束的调用帧均限定在本库。编译、顶层初始化及调用帧调度交给本端 Lua 后端。
 * 库中仍有入口持有、存活的 Ref 或未结束的帧时，数据库不能将其作为空闲模块释放。
 *
 * <p>存档按 {@link LuaRef#refKey() refKey} 保存每个存活 Ref 的入口路径和私有值树，
 * 包括当前没有调用帧的 Ref。未完成的调用请求与私有值树分开记录在同一份快照中。代码页闭包及其捕获的顶层
 * {@code local} 不写入存档，生命周期见 {@link LuaInstance.Version}。
 */
public interface LuaCodeLibrary extends Module {
    /** 数据库存储键。文件路径和 Ref 地址只在取得库之后解析。 */
    String KEY = "lua.code_library";

    /** 只查询本库已发布的页，包括依赖页。未命中返回空，不读文件、不编译、不增加持有。 */
    Optional<LuaCodePage> getPage(String path);

    /**
     * 按文件网规范路径取得并持有一次代码页。读取 {@link LuaFileDetail}，按依赖优先顺序装载。
     * 同库并发首次加载同一页时共用一次成功构建。每次成功都须配对调用 {@link #releasePage}。
     * 只需要运行实例时可直接调用 {@link #instantiate}。
     *
     * @throws IOException 文件或依赖读取、解析失败
     * @throws IllegalArgumentException 路径或文件类型无效，或存在循环 import，诊断包含出错路径
     * @throws IllegalStateException 编译或顶层初始化失败，保留原始原因和已有成功版本
     * @throws SecurityException 文件越出允许的包根
     */
    LuaCodePage load(String path) throws IOException;

    /**
     * 按对象身份归还一次显式装载。不得扣减 Ref 的持有，也不能释放同路径后来创建的页。
     * 仅回收其余入口、Ref 和帧均不再需要的页，配对归还文件网入口。
     * 持有代码页只保留当前版本。历史执行资源的释放规则见 {@link LuaInstance}。
     *
     * @return 确实归还一次持有时为 true，外库、过期或没有显式持有的页返回 false
     */
    boolean releasePage(LuaCodePage page);

    /**
     * 按路径装载并创建拥有独立值树的 Ref。文件和编译错误同 {@link #load}。
     * 成功时入口由 Ref 持有，调用方只需关闭 Ref。失败不登记 Ref，也不遗留入口持有。
     */
    LuaRef instantiate(String path) throws IOException;

    /** 只按完整的本地地址查找本库仍接受调用的 Ref。旧地址不能命中复用相同编号的新对象。 */
    Optional<LuaRef> ref(String address);

    /**
     * 按持久标识查找本库的 Ref。首次访问已读入的存档时，按根路径装载当前代码页，
     * 恢复私有值树，沿用 refKey 并分配新的本地身份。并发查询同一键只发布一个实例。
     * 键不存在或 Ref 已开始关闭时返回空，不能凭未知键新建 Ref。
     *
     * <p>沿父节点、导入别名和目标文件路径逐层匹配。匹配的节点保留旧值，包括显式 nil。
     * 新分支和改指其他文件的分支使用各自的默认值，已移除的分支不再挂入新树。
     * 恢复失败时保留原快照供重试，不能发布半棵值树或遗留文件入口持有。
     *
     * @throws IOException 文件或依赖读取、解析失败
     * @throws IllegalStateException 编译、初始化或私有值恢复失败
     * @throws SecurityException 文件越出允许的包根
     */
    Optional<LuaRef> ref(UUID refKey) throws IOException;

    /**
     * 强制终止本库的 Ref。立即拒绝新调用，请求取消所有未结束的帧，待执行现场解除后归还资源。
     * 可在平滑关闭期间调用，重复请求无副作用。
     *
     * @throws IllegalArgumentException Ref 属于其他库
     */
    void destroy(LuaRef ref);

    /**
     * 在安全执行边界一次取得本库的 Ref 和未完成调用。世界保存时按所属账号整体替换上次快照，
     * 空快照也须写回。Ref 创建、私有值变化、注销及请求增减都应使存档置脏。
     * 保存不依赖模块空闲释放。退出时先固定快照，再清理运行帧，卸载清理不能覆盖已保存的快照。
     *
     * @throws IllegalStateException 不能取得一致且可保存的快照，保留上一份完整存档
     */
    Snapshot snapshot();

    /**
     * 宿主向新库一次性装入本端、本账号的存档。校验通过后一起登记 Ref 快照和待重跑请求。
     * 此时不读脚本、不创建帧。按 {@link #ref(UUID)} 首次使用时恢复实例，
     * 后端就绪后由宿主调用 {@link #replayPendingCalls()}。
     *
     * @throws IllegalArgumentException Ref 键不一致、调用标识重复、请求没有对应的 Ref 或入口路径不符。
     *         校验失败不改变库中数据
     * @throws IllegalStateException 已经读档或库中已有 Ref 或调用，禁止覆盖运行中的数据
     */
    void restore(Snapshot snapshot);

    /** 同一保存时点的不可变数据，不持有 Lua 运行时对象。 */
    interface Snapshot {
        /**
         * 持久标识到 Ref 快照的只读映射，键等于快照的 {@link LuaRef.Snapshot#refKey()}。
         * 包括空闲 Ref 和读档后尚未实例化的 Ref，保存时无须为后者装载脚本。
         */
        Map<UUID, LuaRef.Snapshot> refs();

        /** 按原提交顺序保存的只读请求列表。每项都能通过 refKey 在 {@link #refs()} 中找到目标。 */
        List<LuaRef.Invocation> pendingCalls();
    }

    /**
     * 按提交顺序取得当前库所有未结束调用的只读快照。每个排队、运行或挂起的帧只记一次
     * {@link LuaRef.Frame#invocation()}，帧内的嵌套函数不单独登记。已完成、失败或已取消的调用排除。
     *
     * <p>包含读档后尚未重跑的请求。请求转入新帧时沿用 callId，不能丢失或重复计入。
     * 清单不保存协程、局部变量、剩余等待时间或旧代码。
     */
    List<LuaRef.Invocation> pendingCalls();

    /**
     * 读档并且本端 Lua 后端就绪后，由宿主唤起有待重跑记录的库，按原顺序重新提交。
     * 只消费本次读档带入的记录，不能用当前运行帧的清单作为输入。重复调用、在线 init
     * 或玩家重连均不能在同一次游戏中重复提交同一条记录。
     *
     * <p>通过 {@link #ref(UUID)} 取得对应 Ref，再按导入别名定位目标，校验当前权限。
     * 同一 Ref 的多个请求复用恢复后的实例。导入路径失效或改指其他文件时不能误调新分支。
     * 用当前代码和原始参数从函数开头创建新帧。入口失效时记录该项错误，继续处理其他项。
     * 请求接收额度不足时保留尚未重跑的记录，后续游戏刻有空位时按原顺序重试。
     * 之前已生效的操作不会自动撤销，要求只生效一次的业务须按调用标识和操作位置去重。
     *
     * @return 本次成功重新提交的调用数
     * @throws IllegalStateException 后端尚未就绪，此时不消费记录
     */
    int replayPendingCalls();

    /** 页发布版本与各个 Ref 采纳版本分别判断。同一次检查中两者的结果可以不同。 */
    enum UpdateResult {
        /** 当前对象已经是目标版本。 */
        UNCHANGED,
        /** 当前对象已成功切换版本。 */
        UPDATED,
        /** 页保留当前发布版本，或 Ref 保留原私有数据。原因由该对象的 updateError 提供。 */
        FAILED
    }
}
