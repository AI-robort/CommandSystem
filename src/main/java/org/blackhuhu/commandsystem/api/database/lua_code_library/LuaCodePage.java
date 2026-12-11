package org.blackhuhu.commandsystem.api.database.lua_code_library;

import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.file_web.ImportWebNode;

import java.io.IOException;
import java.util.Optional;

/**
 * 一份库内一个规范文件路径对应一个稳定代码页。首次编译并完成顶层初始化后才对外可见。
 * 页内按本文件的版本戳复用编译原型，不向调用方暴露原型或运行环境。
 * 页和根 {@link LuaInstance} 在热更新时保持身份，已有帧继续使用创建时选定的版本。
 * 页被回收后，同路径再次装载会产生新页，旧页不能再创建 Ref 或触发更新。
 */
public interface LuaCodePage {
    /** 所属代码页库。所有导入都在同一库内解析。 */
    LuaCodeLibrary library();

    /** 文件网中包含来源和包根的规范路径，作为库内键和编译诊断的文件名。 */
    String path();

    /**
     * 当前页唯一的共享模板，首次编译前由库创建。构建候选版本时模板身份不变。
     * 需要同时读取已发布的函数和依赖时，只取一次 {@link LuaInstance#version()}。
     */
    LuaInstance compiled();

    /**
     * 从本页创建一个新 Ref，不重复执行同一版本的顶层代码。依赖页也可以成为独立入口。
     * Ref 单独持有文件根，归还页的显式持有不会影响它。
     *
     * @throws IOException 取得文件入口时读取或解析失败
     * @throws IllegalStateException 页已回收或无法创建可用的值树
     */
    LuaRef instantiate() throws IOException;

    /**
     * 在装载或帧间边界检查本页及依赖。库强持有传给 {@link ImportWebNode#read(DirtyMarkTransfer)}
     * 的脏标记，文件变化只置脏。刷新期间到达的新变化留给下一轮。
     *
     * <p>先检查循环引用，再按依赖顺序准备候选版本。源文件未变、只有依赖变化时复用本页
     * 的编译原型，重新绑定依赖版本。整个候选图内同一页只能选中一个版本。
     * 依赖换版时同时准备库内受影响的父页，整组成功后一起发布，避免父页继续占用旧依赖。
     * 失败时整组保持当前版本，已有 Ref 的业务数据不变。已建帧持有的旧图不受发布影响。
     *
     * @return 本页的发布结果。其他 Ref 是否已采纳该版本由各自的 {@link LuaRef#checkUpdate()} 判断
     * @throws IllegalStateException 页已回收或当前执行位置不允许切换版本
     */
    LuaCodeLibrary.UpdateResult checkUpdate();

    /** 最近一次装载或依赖刷新失败的原因。下次成功检查后清空。 */
    Optional<Throwable> updateError();
}
