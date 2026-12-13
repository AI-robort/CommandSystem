package org.blackhuhu.commandsystem.api.sub_system.lua.lua_runtime;

import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.sub_system.lua.LuaModule;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_kernel.LuaKernel;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_executor.LuaExecutor;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_share.LuaMailbox;
import org.blackhuhu.commandsystem.api.sub_system.file_web.WebNode;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library.LuaCodePage;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_system_variable.LuaSystemVariableSource;

import java.util.List;
import java.util.Map;

/**
 * 面向当前代码库的 Lua 运行环境。一个逻辑端只有一个核心、一个 LuaState 和一个执行器。
 * 集成服务器与同进程客户端仍是两个逻辑端。客户端使用一份库，服务端按账号隔离代码库。
 * 运行环境提供库内查找与实例化入口，增加账号只增加库内状态，不创建新核心或工作池。
 *
 * <p>核心负责源码编译、闭包创建和宿主安装。宿主按端装配一次，执行时从当前帧取得
 * 库、调用者和权限。不同账号不共享脚本闭包及其顶层 local。
 * 同一库的同页同版本只初始化一次，所有工作线程可复用已发布的模板。
 *
 * <p>Lua 对象的访问权随帧的执行片段移交。接口中的所属 Lua 线程指当前独占该帧的
 * 调度线程，或执行装配和库操作的受控线程。外部通过 {@link LuaExecutor#atBoundary}
 * 提交需要本库暂时停止进入新片段的操作。共享的全局表只能在本端互斥装配期修改。
 * <pre>{@code
 * var result = runtime.executor().atBoundary(runtime.library(), () -> runtime.instantiate(fileName));
 * }</pre>
 */
public interface LuaRuntime extends AutoCloseable {

    /** 此库所属的后端模块。kernel() 和 executor() 与该模块返回的对象分别相同。 */
    LuaModule module();

    /** 本逻辑端唯一的核心。所有账号、工作线程和 Lua 串行线程共用同一对象及 LuaState。 */
    LuaKernel kernel();

    /** 当前库。服务端由已校验的账号上下文选定，不从线程或脚本传入的账号名推断。 */
    LuaCodeLibrary library();

    /**
     * 旧版邮箱入口。当前调度通过调用标识及每次等待独立的事件键接收结果。
     *
     * @throws UnsupportedOperationException 运行环境未提供旧版邮箱
     * @deprecated 仅保留旧接口签名，当前调度无需创建邮箱。
     */
    @Deprecated
    LuaMailbox mailbox();

    /**
     * 本 Runtime 装配时固定的系统变量来源，键为 item、camera.position 等静态路径。
     * 名称及来源非 null，支持 item.&lt;view&gt; 这样的单段名称参数。
     * 参数仅匹配 Lua 标识符，路径不能重叠或互为父子。注册可用来源不代表建立订阅；
     * 每份业务状态只订阅其编译版本声明使用的项。未提供此能力的 Runtime 返回空表。
     */
    default Map<String, LuaSystemVariableSource> systemVariables() { return Map.of(); }

    /** 本端唯一的帧调度器，所有账号共用。 */
    LuaExecutor executor();

    /**
     * 当前库已成功发布的全部 Ref 句柄快照。
     * 每个 Ref 管理自己的值节点树并引用共享编译图，依赖模板不另行登记为 Ref。
     * 初次实例化失败的半成品不进入此注册表。
     *
     * @return Ref 列表，非 null
     */
    List<LuaRef> instances();

    /**
     * 按地址取实例（外部地址调用的入口）。
     *
     * <p>地址格式为 {@code 指纹@id}（见 {@link LuaRef#address()}）——地址
     * 本身携带组合标识（id 定位 + 指纹校验），用于防止 id 复用的旧引用误认：
     * id 命中而指纹不匹配的地址找不到实例。
     * 此保证以指纹不碰撞为前提；地址不是权限凭据，仅在本 Runtime 会话内解释。
     *
     * @param address 实例地址（{@code 指纹@id}）
     * @return 对应实例；地址无效 / 实例已销毁（残留引用）返回 null
     */
    LuaRef ref(String address);

    /**
     * 创建 Ref 私有值节点树，复用代码页共享 Instance 和编译版本。
     *
     * <p>帧间边界取得根及依赖版本后，按每条接线递归创建 LuaValueTable。
     * 不同路径、不同别名引用同一 Instance 时也分别创建业务表，不按 Instance 去重。
     * 编译图复用节点，状态图展开为树；循环依赖拒绝展开。
     *
     * <p>每个节点独立复制 initialValues，复制映射在不同节点之间不共用，
     * 避免相同默认表在重复出现位置共享；节点内部的数据别名和循环引用保留。
     * 建立子节点列表及实际 Lua 接线表，别名接到子节点 valueTable，
     * 准备“值节点 → 编译版本”快照，全部成功后才登记 Ref。
     *
     * <p>不重新编译、不创建共享 Instance/env/页闭包、不重复执行顶层代码。
     * 值节点及其接线表为 Ref 私有，可变 local/upvalue 仍属于共享闭包。
     * 失败不登记半成品或留下环境业务绑定。
     *
     * @param fileName 已成功装载的根页文件名
     * @return 私有状态树已初始化并登记的 Ref，非 null
     * @throws IllegalArgumentException 根页或依赖缺失、未装载或成环
     * @throws IllegalStateException 线程错误或当前有帧激活
     * @throws RuntimeException 模板刷新或状态树初始化失败
     */
    LuaRef instantiate(String fileName);

    /**
     * 从入口文件构建文件网，完整队列装载后创建 Ref。
     * import 相对各自文件所在目录；页按所属代码库和规范路径复用。
     * 与已有入口相同，必须在所属 Lua 线程的帧间边界调用。
     * 每个 Ref 持有一次入口使用计数；创建失败或 Ref 销毁时配对归还。
     * 最后一个使用者退出后撤销入口并 GC；外部显式 addRoot 的手动持有不受影响。
     */
    LuaRef instantiateFile(String path);

    /**
     * 由客户端宿主为来源界面创建临时 Ref。文件与模板按库复用，来源随 Ref 独立绑定。
     * 同页在两个界面中创建时，导入函数、事件、挂起恢复和异步指令均使用各自的原始上下文。
     * 该 Ref 及其调用不进入存档。页面关闭时释放 Ref，未完成操作不得改投其他界面。
     *
     * @param path 规范文件网入口
     * @param source 宿主创建的本地界面上下文，不能从脚本参数或网络数据还原
     * @return 已绑定来源的临时实例
     * @throws IllegalStateException 在服务端创建界面实例，或当前不在允许实例化的边界
     * @throws NullPointerException source 为 null
     */
    LuaRef instantiateFile(String path, RenderContext source);

    /**
     * 将已完成初始装载的根节点放入本 Runtime 的文件队列，扩展 import 并装载代码页。
     * 同步返回成功装载的根页；不创建 Ref、不增加入口使用计数。调用方须自行持有根。
     * 预装载的本地文件页在 Runtime.close 时统一释放。调用线程规则同 instantiate。
     */
    LuaCodePage loadFiles(WebNode<?> rootNode);

    /**
     * 销毁本 Runtime 已登记的 Ref，清理其私有状态与帧。
     *
     * <p>先使 isDestroyed 返回 true，移除地址索引，将对外 id 还池；
     * 旧地址即使遇到 id 复用，也须经指纹校验而失效。
     * 按完整身份清理该 Ref 的调用与等待，不能只按可复用的 id 清理。
     *
     * <p>经 {@link LuaExecutor#cancelFrames(LuaRef)} 取消其排队、挂起与运行中帧，
     * 注销事件和定时等待，阻止迟到结果恢复旧帧。正在执行的片段到中断点退出，
     * 执行器解除连接后才能释放该 Ref 的状态树、调用栈及节点版本快照。
     *
     * <p>共享 Instance、env、代码表和编译依赖图由代码库及其他帧继续持有，
     * 销毁 Ref 不清空这些模板，也不能解除另一 Ref 的当前绑定。
     * 文件页按剩余入口和成功版本可达性回收，精确注销自身订阅及库登记，再归还入口使用计数。
     * 销毁标记立即生效；文件资源在所属 Lua 线程的帧间边界清理，因此此方法可先返回。
     * Runtime 关闭会取消其全部帧；运行中的片段仍在中断点退出。
     * 执行器关闭后只同步注销 Java 文件登记，线程退出回调补偿尚未执行的文件清理任务。
     *
     * @param ref 待销毁 Ref，必须属于本 Runtime 注册表
     * 重复销毁本 Runtime 的同一 Ref 幂等。
     * @throws IllegalArgumentException ref 不属于本 Runtime 或从未登记
     */
    void destroy(LuaRef ref);

    /**
     * 释放当前库的 Ref、文件订阅与入口使用计数。端级核心与工作线程由所属后端统一关闭。
     * 文件清理可在 Lua 线程的下一个帧间边界完成，此方法不等待正在执行的片段退出。
     */
    @Override default void close() {
        for (LuaRef ref : instances()) destroy(ref);
    }
}
