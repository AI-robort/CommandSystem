package org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_runtime.LuaRuntime;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 客户端使用一份代码库，服务端每个账号各有自己的库。库共享本逻辑端的核心与执行器，
 * 代码页、闭包、顶层 local、依赖缓存和 Ref 按库隔离。同名文件不能串用其他账号的模板。
 *
 * <p>同库同一页版本只编译和初始化一次。不同 Ref 复用模板，私有值树按路径分别展开。
 * 添加工作线程、移交执行片段或恢复挂起帧均不得重复装载代码页。
 *
 * <pre>
 * library.create(fileName)
 *   → page.reload(source, wiring)  // 依赖页先成功装载
 *   → runtime.instantiate(fileName)
 *   → ref.call(function, args)
 * </pre>
 *
 * <p>源码读取、文件监听和 import 解析由外部装载方负责。
 * 页发布与依赖刷新在本库没有活动片段的安全边界或与执行互斥的装配期完成。
 * 本版接线必须来自同库且不成环。
 */
public interface LuaCodeLibrary {

    /** 所属 Runtime，非 null；代码页经它取得编译核心。 */
    LuaRuntime runtime();

    /** 文件名是否已登记；空页也算已登记，不表示已有可运行模板。 */
    boolean exists(String fileName);

    /** 按非空库内文件名查询代码页；未登记返回 null。 */
    LuaCodePage load(String fileName);

    /**
     * 返回已登记的同名代码页；不存在时创建并登记空页。
     * 新页的 prototype、compiled 为 null，版本戳为 0，接线声明为空。
     * 后续通过 {@link LuaCodePage#reload(String, java.util.Map)} 发布共享模板。
     * 重复 create 返回同一对象；内容更新通过原页 reload 完成，保持代码页及 Instance 对象身份。
     *
     * @param fileName 非空库内身份键，不隐式解释为磁盘路径
     * @return 属于本库的已有或新建代码页，非 null
     * @throws IllegalArgumentException 文件名无效
     */
    LuaCodePage create(String fileName);

    /**
     * 按持久标识查找本库 Ref。读档后首次使用时从入口装载当前代码并按路径恢复私有值树。
     * 仅复用原别名和文件路径均匹配的分支。并发首次访问只发布一份实例。
     * @return 未登记或正在关闭的实例返回空，未知标识不触发创建
     * @throws IllegalStateException 入口装载或值树恢复失败，保留原快照供重试
     */
    Optional<LuaRef> ref(UUID refKey);

    /**
     * 在同一库安全边界取得持久 Ref 及未完成请求。包含空闲和尚未恢复的实例，
     * 排除绑定临时界面上下文的实例及其事件。监听标记、回调闭包及其回调帧只在运行期持有。
     * 即使快照为空也须替换旧存档。退出前先保存，关闭清理不能覆盖已保存的数据。
     * @throws IllegalStateException 无法取得一致快照，保留上一次完整存档
     */
    Snapshot snapshot();

    /** 同一时点的不可变存档，包含重跑所需的指令记录，不持有执行现场。 */
    interface Snapshot {
        /** 键与对应实例的持久标识一致。 */
        Map<UUID, LuaRef.Snapshot> refs();

        /** 按原提交顺序排列，每项均能在 refs 中找到目标。 */
        List<LuaRef.Invocation> pendingCalls();
    }

    /**
     * 一次性向空库装入存档，只登记快照和待重跑请求，不启动脚本。
     * 校验实例键、调用 ID 唯一性、入口路径及别名链，失败不得部分登记。
     * @throws IllegalArgumentException 快照不一致
     * @throws IllegalStateException 库已有实例、请求或已读档
     */
    void restore(Snapshot snapshot);

    /** 未结束的持久调用，包含读档待重跑项。排队、运行或挂起时每个调用只记录一次。 */
    List<LuaRef.Invocation> pendingCalls();

    /**
     * 后端就绪后按原顺序重跑读档请求。校验当前权限和每一级导入目标，
     * 沿用调用 ID 和原参数，从入口创建新帧。重连或重复调用不能再次提交已接收项。
     * 容量不足时保留剩余请求，在后续游戏刻重试，同一 Ref 的新调用不得插队。
     *
     * <p>按调用内的指令顺序和原文核对已发出的 Command。已确认的结果直接复用，
     * 原文变化或结果未知时拒绝重发。普通脚本计算和私有值写入仍可能再次执行。
     *
     * @return 本次成功重新提交的调用数
     * @throws IllegalStateException 后端尚未就绪，保留全部待重跑项
     */
    int replayPendingCalls();
}
