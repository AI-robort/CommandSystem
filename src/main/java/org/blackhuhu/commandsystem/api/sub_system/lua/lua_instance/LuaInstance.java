package org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library.LuaCodePage;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_runtime.LuaRuntime;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.Prototype;

import java.util.Map;

/**
 * LuaInstance —— 代码页共享模板的稳定对象身份。
 *
 * <p>热更新只替换 version，不更换 Instance。编译图可以复用同一 Instance，
 * Ref 的值树按每条接线路径展开，一个 Instance 因而可以对应多个 LuaValueTable。
 * 私有状态不能再按 Instance 汇总成一张值表。
 *
 * <p>env 在 Instance 生命周期内固定，所有版本的页闭包均捕获同一 env。
 * 新代码表、初始值和依赖版本图检查成功后整份发布，不原位改写旧代码表。
 * 共享 env 的固定元表通过当前帧的 ExecutionContext 查找具体值节点及捕获版本，
 * 不得把最后一次调用的 Ref 或值表写入共享 env。不同帧可以并行调用同一闭包。
 * 顶层可变 local/upvalue 属于当前库的页版本，读写通过本端串行线程保护，
 * 不同账号库不共享这些闭包。Ref 私有数据经各自的值节点访问。
 */
public interface LuaInstance {

    /** 稳定代码页，非 null。 */
    LuaCodePage thisPage();

    /** 所属 Runtime，非 null，依赖须来自同库。 */
    LuaRuntime runtime();

    /** 最近成功发布的编译版本，非 null；已有帧使用捕获的版本。 */
    Version version();

    /** 本 Instance 固定的路由 env。挂起、移交或热更新都不替换该表。 */
    default LuaTable env() {
        return version().env();
    }

    /** 最新成功发布的整张代码表；需要版本一致性时先读取一次 version()。 */
    default LuaTable codeTable() {
        return version().codeTable();
    }

    /**
     * 按当前帧的 bindings 为指定值节点接线，不创建、复制或初始化业务数据。
     * values.instance() 必须是本对象，ownerRef 必须是当前帧所属 Ref。
     * 版本按值节点从帧快照取得，不能只按 Instance 查找或读取最新 version。
     * values 必须是当前逻辑栈中本 Instance 最靠上的出现位置，不能从整树任选节点。
     *
     * @param values 实际调用路径的值节点，非 null
     * @throws IllegalArgumentException 值节点不属于本 Instance 或当前帧
     * @throws IllegalStateException 没有匹配激活帧或访问线程错误
     */
    void valueReload(LuaValueTable values);

    /**
     * 使用显式指定的帧版本接线，供旧帧恢复和调用栈重装。
     * 同一帧内同版本重入不同值节点时允许切换，离开入口后由帧恢复此前路由。
     * 不得覆盖其他激活帧的连接；values 与 version 均须属于本帧快照。
     * 恢复物理路由时，每个 Instance 只装载逻辑栈中最靠上的节点。
     *
     * @param values 本次实际调用的值节点，非 null
     * @param version 本 Instance 的具体编译版本，非 null
     * @throws IllegalArgumentException 节点、版本或帧归属不匹配
     * @throws IllegalStateException 没有匹配激活帧或访问线程错误
     */
    void valueReload(LuaValueTable values, Version version);

    /**
     * 执行片段退出时仅解除本帧在该 Instance 上的路由，不改动共享 env 或其他帧的绑定。
     * 不删除业务值，不弹出逻辑栈；挂起后由执行器按原帧版本恢复。
     * 必须在当前帧仍激活时对其涉及的所有 Instance 调用。
     */
    void valueUnload();

    /**
     * 一代共享编译模板，结构只读，运行期 env 路由由节点调用栈决定。
     *
     * <pre>
     * env.__index                 → 当前调用值节点.valueTable()
     * env.__newindex              → rawset(同一值节点.valueTable(), key, value)
     * 值节点.valueTable 元表.code   → 本帧捕获的共享 codeTable
     * 值节点.valueTable 元表.wiring → Instance 创建的路径接线表
     * 值节点.valueTable.__index    → 查找钩子：
     *                                code 函数 → 绑定值节点的方法入口
     *                                未命中 → wiring[key]
     * 运行时 wiring[alias]         → 子值节点.valueTable()
     * 运行时 wiring.__index       → Runtime.kernel().globals()
     * codeTable.__index           → 共享接线表（alias → 子 Instance.env）
     * 共享接线表.__index           → Runtime.kernel().globals()
     * 页函数的 _ENV                → 固定 Instance.env()
     * </pre>
     *
     * <p>env 本体始终为空，已有变量赋值也经过 __newindex，读写指向同一业务表。
     * 业务表元表保存按路径生成的实际接线，Version 不保存业务值或另建 valueView。
     * env 按帧所选版本查代码，不能通过最新 codeTable 替代旧帧的代码查找。
     * 多级属性读写直接沿值节点表完成，不改变执行栈；取得方法返回节点入口，
     * 实际调用才入栈，真实返回或错误展开出栈恢复。
     *
     * <p>挂起时保留逻辑栈，只解除物理接线；恢复时重装原版本及节点路由。
     * 同一版本在栈中出现多次时，env 指向最上方那次出现的值节点。
     * 未绑定的业务 env 读写报错；装载期使用候选初始值入口。
     * LuaTable 只在所属 Lua 线程访问，共享代码表和框架元表不由业务任意改写。
     */
    interface Version {

        /** 所属稳定 Instance，非 null。 */
        LuaInstance instance();

        /** 本代只读编译结果，非 null。 */
        Prototype prototype();

        /** 本代成功发布的页版本序号，冻结后不变。 */
        long timestamp();

        /** Instance 固定的共享 env，非 null；不同版本返回同一表。 */
        LuaTable env();

        /**
         * 本代只读共享导出定义表，非 null。入口 rawget 取得定义并绑定具体值节点，
         * 不向业务代码直接暴露能够绕过跨页节点入口的裸共享闭包。
         */
        LuaTable codeTable();

        /**
         * 别名 → 子编译版本的不可变快照，无依赖时为空。
         * 编译图中同页复用版本且不成环，状态树则按各条路径分别展开。
         * 共享模板接到子 Instance 固定 env；运行时通过值节点元表保留具体路径。
         */
        Map<String, Version> instances();

        /**
         * 只读初始值模板，非 null。每个值节点独立深复制可变表，
         * 复制映射不得跨不同节点共用，否则重复同页仍会共享内部数据。
         * 节点内部的数据别名和循环引用保留；初始数据限可复制的 Lua 标量与数据表，
         * 不包含函数、线程或 userdata，导出函数属于 codeTable。
         */
        LuaTable initialValues();

        /**
         * 本代顶层业务字段名，只读、保留 Lua 大小写；包含显式初始化为 nil 的字段，
         * 不包含 local、函数定义、导入别名或运行库能力。供 HTML 参数装配校验，
         * 不读取 Ref 私有值，也不把所有函数／局部变量暴露为组件入参。
         * 未提供声明元数据的扩展实现默认不公开参数字段。
         */
        default java.util.Set<String> valueKeys() { return java.util.Set.of(); }

        /**
         * 编译前扫描所得的本页系统变量静态路径，不包含 import 子页需求。
         * 只读、去重；编译版本发布后不再变化。业务状态据此按需持有外部来源 token。
         */
        default java.util.Set<String> systemVariables() { return java.util.Set.of(); }

        /** 当前帧连接的值节点。本线程无匹配帧时返回 null，不读取其他线程的绑定。 */
        LuaValueTable boundValue();

        /**
         * 内部入口，委托 instance().valueReload(values, this) 重装路由。
         * 同帧重入同版本另一节点时允许切换，帧负责保存和恢复此前层级。
         *
         * @param values 当前实际调用的私有值节点，非 null
         */
        void bind(LuaValueTable values);

        /**
         * 内部入口，只解除本次 env 的物理路由，不删除数据、元表或弹出逻辑栈。
         * owner 须匹配当前值节点所属 Ref；执行器另核对当前帧对象。
         * 真实返回时由帧决定是否 valueReload 恢复较早节点；
         * 片段退出时通过 instance().valueUnload() 清理节点元表。
         *
         * @param owner 当前帧所属 Ref，非 null
         */
        void unbind(LuaRef owner);
    }
}
