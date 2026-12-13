package org.blackhuhu.commandsystem.api.sub_system.lua.lua_code_library;

import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaInstance;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.UpdateResult;
import org.squiddev.cobalt.Prototype;

import java.util.Map;

/**
 * LuaCodePage —— 稳定身份的代码页，保存编译结果和共享 Instance 依赖版本图。
 *
 * <p>源码装载时编译 Prototype、创建捕获 Instance 固定 env 的顶层闭包并同步执行，
 * 将导出函数、依赖版本图和初始值模板一起发布。同库的多个 Ref 复用同一 compiled，
 * 不重复执行顶层代码。顶层只定义导出函数和初始数据，不挂起、不执行依赖
 * 页的业务方法。共享 env 通过当前帧定位具体路径值节点，线程切换不再执行顶层代码。
 *
 * <p>发布时合并分析导出闭包、嵌套函数及可达表的共享访问。同一上值只要存在写入，
 * 读取它的入口也要受保护。不能判定归属时交给同一串行入口或拒绝发布。
 *
 * <p>Instance 对象身份保持稳定，热更新仅发布新的 Instance.Version。
 * 已发布版本的代码表和依赖图不原位修改。更新依赖也构建新模板版本，
 * 让新帧取得新版编译图，旧帧持有原图和原状态树。共享闭包中的可变 local/upvalue
 * 仍是共享状态；各 Ref 的私有数据须通过 env 的 value 写入口保存。
 */
public interface LuaCodePage {

    /** 非空库内文件名；同时用于依赖查找和源码诊断。 */
    String fileName();

    /** 最近一次成功发布的顶层 Prototype；空页为 null，发布后只读。 */
    Prototype prototype();

    /**
     * 本页共享根 Instance；空页为 null。
     * 首次成功发布后对象身份不变，热更新仅替换其 version 引用。
     * 读取编译执行版本用 {@link LuaInstance#version()}。
     */
    LuaInstance compiled();

    /**
     * 本页最近成功发布的版本序号；空页为 0，成功发布后严格递增。
     * 源码重载或依赖刷新都算发布，不是墙上时钟；跨页还须比较页身份。
     */
    long timestamp();

    /**
     * 本页接线声明：非空文件路径 → 合法 Lua 标识符别名。
     * 路径由外部装载方统一解析，并作为库内文件名原样查找；本页不读取文件。
     * 同一路径作为 Map 键只保留一项，使用普通 put 构建时以最后写入的别名为准。
     * 返回不可变快照；无依赖或尚未装载时返回空映射。
     */
    Map<String, String> wiring();

    /** 所属代码库，非 null；所有依赖从这个库解析。 */
    LuaCodeLibrary getLibrary();

    /** 最近一次装载或依赖刷新失败的原因；未失败或之后已成功更新时为 null。 */
    Throwable updateError();

    /**
     * 编译源码、构建候选共享模板，并统一发布本页的新版本。
     *
     * <p>先检查参数、同库依赖和声明图是否成环，依赖页必须已有可运行模板；
     * 再按依赖优先顺序检查依赖更新，从同一组成功发布的依赖 Version 固定编译图。
     * 候选模板复用 Instance 固定 env，使用新的代码表、依赖版本图和初始值模板，
     * 从新 Prototype 创建闭包并执行顶层代码，全部成功后才发布本页 Version。
     * 导出函数名不能与接线别名冲突；顶层 return 不作为自动导出。
     *
     * <p>装载期函数定义进入代码表，普通初始数据赋值进入 initialValues；
     * 发布后普通赋值由 env.__newindex 写入当前调用值节点的业务表。
     * 初始值中的可变表不会直接交给 Ref，每个路径值节点分别深复制。
     *
     * <p>失败保留本页原 prototype、compiled.version、wiring 和 timestamp，并记录诊断；
     * 不改动任何 Ref 的 value。依赖页此前独立成功发布的更新不因本页失败回滚。
     * 顶层宿主副作用不能通过丢弃候选模板回滚，初始化只应定义代码和初始数据。
     * 本库存在运行片段时不能发布，外部热更新请求在本库的安全边界处理。
     *
     * @param source 非 null、按 UTF-8 编译的源码；空字符串是合法空 chunk
     * @param wiring 非 null 的整份“文件路径 → 项目内别名”声明；无依赖传 {@code Map.of()}，
     *               实现须复制映射，后续修改入参不影响本页
     * @throws IllegalArgumentException 参数、别名、依赖无效或声明图成环
     * @throws IllegalStateException 不在允许装载的线程或当前有帧激活
     * @throws RuntimeException 编译或模板初始化失败，保留源码名称和原始原因
     */
    void reload(String source, Map<String, String> wiring);

    /**
     * 在帧间边界按依赖优先顺序检查更新，必要时重新发布本页共享模板。
     *
     * <p>只要直接依赖所选模板版本变化，就用本页现有 Prototype 构建新版本，
     * 重新固定编译依赖图；无变化保留 compiled.version 对象。重复引用同页共用同一
     * 版本，一份成功发布的图内同一 Instance 对象不能同时出现两个版本。
     * 共享编译图属于代码页，实际路径接线由 Instance 装载到各 Ref 值节点的元表。
     *
     * <p>候选构建失败保留本页旧模板并返回 FAILED，通过 updateError 取得原因；
     * 依赖检查失败也返回 FAILED。已创建的帧和所有 Ref 私有状态均不改写，
     * 各 Ref 之后通过自己的 checkUpdate 跟进成功发布的根模板。
     *
     * @return 本页未变化、成功发布新版，或刷新失败
     * @throws IllegalStateException 不在允许装载的线程或当前有帧激活
     */
    UpdateResult checkUpdate();
}
