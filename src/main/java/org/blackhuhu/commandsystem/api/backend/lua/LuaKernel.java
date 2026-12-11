package org.blackhuhu.commandsystem.api.backend.lua;

import org.blackhuhu.commandsystem.api.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.database.file_web.ImportWebNode;
import org.blackhuhu.commandsystem.api.database.file_web.detail_file.LuaFileDetail;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodeLibrary;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaCodePage;
import org.blackhuhu.commandsystem.api.database.lua_code_library.LuaInstance;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.util.Side;

import java.util.Map;

/**
 * 后端的 Lua 模块。实现类用 {@link BackendMethod} 按 {@link #KEY} 和 {@link Side#COMMON} 登记，
 * 本端通过 {@code backend.get(LuaKernel.KEY, LuaKernel.class)} 取得核心。
 * 每个逻辑端的运行时各有一个核心、一个执行器和一张宿主方法表。
 *
 * <p>数据库就绪后由后端在初始化时装配宿主方法和执行器，此时不加载账号脚本。
 * 在线刷新失败保留原装配。核心不缓存当前账号或 Ref，代码页和各代执行资源归各自的
 * {@link LuaCodeLibrary} 管理。不同库即使读取同一文件，也不共享闭包和顶层 local。
 */
public interface LuaKernel extends Module, AutoCloseable {
    /** 后端模块键。 */
    String KEY = "lua";

    /** 本次运行的逻辑端，只能是 CLIENT 或 SERVER。 */
    Side side();

    /** 本核心的帧调度入口。 */
    LuaExecutor executor();

    /** 本核心的宿主方法注册入口。 */
    LuaFunctionRegistry functions();

    /**
     * 由代码库按依赖顺序调用，为代码页的稳定模板准备一个候选版本。
     * 使用文件网快照和已选定的直接依赖，不读磁盘或递归装载。编译错误保留文件路径和原始行号。
     * 只有依赖变化时复用页内的编译原型，按别名重新绑定依赖。
     *
     * <p>每个候选版本创建独立的环境和闭包，执行一次顶层初始化，收集导出函数和业务字段默认值。
     * 初始化期间禁止挂起、发出业务指令或调用依赖页的业务函数。
     * 创建 Ref、切换线程或恢复挂起帧都不重复初始化。
     *
     * <p>代码库在本批构建期间持有候选资源，整组成功后统一发布，失败则丢弃整组候选。
     * 编译本身不切换 {@link LuaInstance#version()}，也不修改已有 Ref。
     *
     * @param page 本次装载或更新的代码页，首次装载时已有稳定模板
     * @param source 本页的源码、别名、直接依赖和文件版本戳
     * @param imports 按声明顺序将别名映射到同库的当前版本或本批候选版本，无导入时为空
     * @return 属于 {@code page.compiled()} 的候选版本视图
     * @throws IllegalArgumentException 源码无效、依赖循环、别名或目标不匹配、混用其他库或失效版本
     * @throws IllegalStateException 顶层初始化失败或当前执行位置不允许构建版本
     */
    LuaInstance.Version compile(LuaCodePage page, ImportWebNode.Snapshot<LuaFileDetail> source,
                                Map<String, LuaInstance.Version> imports);

    /** 运行时退出时停止接收调用，取消未结束的帧并释放本端资源。重复关闭无副作用。 */
    @Override
    void close();
}
