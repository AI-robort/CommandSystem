package org.blackhuhu.commandsystem.api.sub_system.lua.lua_file;

import org.blackhuhu.commandsystem.api.sub_system.file_web.WebNode;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library.LuaCodePage;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_runtime.LuaRuntime;
import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.util.Map;
import java.util.Objects;

/**
 * LuaFileDetail —— 能提供 Lua 代码页的文件节点能力接口。
 *
 * <p>读取方只判断本接口：拿到代码页做共享模板查询，或直接在目标运行时里实例化
 * 一个 Ref。源码快照属于物理节点，代码页属于调用方明确指定的 Runtime，节点不缓存
 * Runtime 或 Ref；同一物理文件可以同时装入多个相互独立的 Runtime。
 */
public interface LuaFileDetail extends WebNode<String> {

    /** 最近成功发布的脚本快照；尚未解析时为 null。读取不编译、不推进版本。 */
    Source luaSource();

    /**
     * 本文件 Lua 脚本（源码 → 代码页）的版本戳，不为 null。
     *
     * <p>文件每次更新都重新解析，落到节点里则按分类检查值是否变化：只有 {@code <lua>}
     * 模块或注入的事件函数实际变化并成功发布后才推进；模板表与源码列表不动时也不
     * 盲目推进。未成功发布时返回初值（与任何真实版本都不相等）。读取不编译、不推进戳；
     * 返回只读视图，只用来判"同一版吗"，不比较刻度大小。
     *
     * @return lua 脚本版本
     */
    Stamp luaStamp();

    /** 节点是否正在销毁；销毁期间旧快照仍可读。 */
    boolean isDestroying();

    /** 节点是否已移除。 */
    boolean isRemoved();

    /** 查询指定 Runtime 中已装载的本文件代码页；未成功装载时为 null，不隐式编译。 */
    default LuaCodePage luaCodePage(LuaRuntime runtime) {
        LuaCodePage page = Objects.requireNonNull(runtime, "runtime").library().load(path());
        return page == null || page.compiled() == null ? null : page;
    }

    /**
     * 在给定运行时中实例化一个本文件的 Ref。
     *
     * <p>经 {@link LuaRuntime#instantiateFile(String)} 装载当前文件图并实例化，入口
     * 持有与热更新订阅交给 Runtime 管理。须在所属 Lua 线程的帧间边界调用。
     *
     * @param runtime 目标运行时，不为 null
     * @return 新 Ref，非 null；解析或编译失败时抛出异常，不留下入口持有
     */
    default LuaRef instantiate(LuaRuntime runtime) {
        if (isDestroying() || isRemoved()) {
            throw new IllegalStateException("文件节点正在销毁或已移除: " + path());
        }
        return Objects.requireNonNull(runtime, "runtime").instantiateFile(path());
    }

    /** 不可变脚本输入；代码页按身份判断重编译，内容等价时可沿用同一个对象。 */
    interface Source {

        /** 已清洗的 UTF-8 Lua 源码。 */
        String source();

        /** 原始引用路径 → Lua 别名；只读，无 null，不包含 CSS 或 HTML 挂载依赖。 */
        Map<String, String> imports();
    }
}
