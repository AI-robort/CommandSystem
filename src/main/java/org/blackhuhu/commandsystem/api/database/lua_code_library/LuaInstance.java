package org.blackhuhu.commandsystem.api.database.lua_code_library;

import org.blackhuhu.commandsystem.api.util.stamp.Stamp;

import java.util.Map;
import java.util.Set;

/**
 * 代码页的稳定编译模板。多个 Ref 和多条导入路径可以复用同一个模板。
 * 模板只持有当前发布的版本，不保存历史列表，也不从新版本链接到上一版。
 * 模板不保存当前 Ref、当前调用栈或某条导入路径的业务值。
 *
 * <p>建帧时一次选定整张依赖图并取得所需的执行资源。已排队、正在运行和挂起的帧均算在用。
 * 发布新版时解除模板对旧版的持有。旧版若已无人使用，发布时即可回收；否则最后一个使用它的帧
 * 退出执行现场时解除剩余持有。成功、失败、取消都遵循此规则，不等待 Ref 关闭或下次热更新。
 */
public interface LuaInstance {
    /** 持有此模板的代码页。 */
    LuaCodePage page();

    /**
     * 原子取得最近成功发布的版本。整组发布前仍返回原版本，已创建的帧沿用自己捕获的版本。
     *
     * @throws IllegalStateException 首次装载尚未发布任何版本
     */
    Version version();

    /**
     * 一个候选或已发布版本的只读信息。候选版本只能在同批构建中绑定依赖，发布后才能建帧。
     * 每个版本只执行一次顶层初始化，内部保存闭包、运行环境和业务字段默认值。
     * 创建 Ref 时按值节点分别深复制可变的默认表。保留此视图不会延长旧版执行资源的寿命。
     *
     * <p>闭包捕获的顶层 {@code local} 只在该版本的运行期存在，由本库中使用该版本的 Ref 共享。
     * 存档不写入这些变量，也不重置正在使用的值。读档或发布新版本时按脚本重新初始化，
     * 仍在执行旧版本的帧继续使用旧闭包中的值，直至该版本释放。
     *
     * <p>发布后函数定义和依赖关系固定。函数内的 {@code local} 属于调用帧，
     * 普通业务字段由当前帧路由到具体的 {@link LuaRef.ValueNode}。
     * 对外只提供只读信息，不能直接取得可变的 Lua 表或绕过 Ref 调用裸闭包。
     */
    interface Version {
        /** 所属的稳定模板。 */
        LuaInstance instance();

        /** 本版本的只读标识。候选版本发布后沿用同一戳，源码或依赖换版时生成新戳。 */
        Stamp stamp();

        /** 编译所依据的文件快照戳。只有子页变化时，本戳可以不变。 */
        Stamp sourceStamp();

        /** 导入别名到依赖版本信息的只读映射，按声明顺序排列，不持有子页的历史执行资源。 */
        Map<String, Version> imports();

        /** 本页导出的函数名，只读，不含导入别名或后端宿主方法。 */
        Set<String> functions();

        /** 只读的顶层业务字段名，包含显式初始化为 nil 的字段，排除 local 声明。 */
        Set<String> valueKeys();
    }
}
