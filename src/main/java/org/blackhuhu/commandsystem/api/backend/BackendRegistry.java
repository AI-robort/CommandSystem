package org.blackhuhu.commandsystem.api.backend;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.BackendMethod;

import java.lang.reflect.Method;

/** 单个逻辑端的后端注册表。根指令通过所属端的 function 进入。 */
public interface BackendRegistry {
    /** 手动登记本地后端的类型，首次执行指令时才构造并初始化。同键重复登记报错。 */
    void registerBackend(String key, Class<? extends BackendMethod> type);

    /**
     * 将已登记后端直接声明的实例方法挂到本端指令树。方法参数为 (CommandFrame, DataObject)
     * 或 (DataObject)，返回 CompletionStage&lt;DataObject&gt;。跨端入口只由自动注册建立。
     * @throws IllegalArgumentException 模块键未知、方法不匹配或路径冲突
     */
    void registerCommand(String template, String backendKey, Method method);

    /** 设置最新初值，已加载时刷新当前实例。模块键不存在时抛出 NoSuchElementException。 */
    void update(String backendKey, DataObject data);

    /** 释放空闲实例，保留声明。未知、未加载或仍被占用时返回 false。 */
    boolean release(String backendKey);
}
