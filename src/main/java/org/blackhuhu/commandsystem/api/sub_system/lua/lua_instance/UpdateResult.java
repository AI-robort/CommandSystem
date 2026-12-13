package org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance;

/**
 * UpdateResult —— 代码页共享模板刷新，或 Ref 跟进模板的检查结果。
 *
 * <p>LuaCodePage.checkUpdate 描述本页是否发布新模板；
 * LuaRef.checkUpdate 描述本 Ref 是否跟进新 Version、状态树拓扑及节点版本快照。
 * 两者不必返回相同结果：页可能已由其他 Ref 更新，本 Ref 尚未跟进。
 * 成功更新保留已有 Ref 值表，已创建的帧继续使用原编译图和原值节点树。
 */
public enum UpdateResult {

    /** 所检查对象没有变化，继续使用当前模板或状态树拓扑。 */
    UNCHANGED,

    /** 本页已发布新模板，或本 Ref 已跟进新 Version、状态树拓扑及节点版本快照。 */
    UPDATED,

    /** 更新失败，当前对象保留旧版本；通过对应 page/ref.updateError 取得诊断。 */
    FAILED
}
