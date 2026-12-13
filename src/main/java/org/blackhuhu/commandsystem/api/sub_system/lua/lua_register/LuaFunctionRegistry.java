package org.blackhuhu.commandsystem.api.sub_system.lua.lua_register;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry;
import org.blackhuhu.commandsystem.api.backend.Command;
import org.blackhuhu.commandsystem.api.gui_vm.RenderContext;
import org.blackhuhu.commandsystem.api.sub_system.lua.LuaModule;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_instance.LuaRef;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

/**
 * {@link LuaModule} 的下属函数注册表。自动注册桥将 {@link LuaApiHost} 中胜出的
 * {@link LuaCallable} 方法封装为函数容器，与显式登记的入口共用一张表。
 *
 * <p>业务函数只来自本端注册表。一个前缀在本端没有可装配的函数时不建表，
 * 核心不按业务名称补装函数。页面操作统一交给后端指令处理，
 * 自动注册、手动登记和装配均拒绝已取消的 gui 前缀。
 */
public interface LuaFunctionRegistry {

    /** 该前缀下存在至少一个已登记的函数时返回 true。 */
    boolean hasPrefix(String prefix);

    /** 指定前缀下的只读函数快照，未登记时返回空列表。 */
    List<LuaFunctionContainer> byPrefix(String prefix);

    /**
     * 当前逻辑端全部函数的只读快照。键为解析注解别名后的完整路径 {@code prefix.name}，
     * 可直接供装配器遍历。取得快照不创建账号、页面或 Ref。
     */
    Map<String, LuaFunctionContainer> snapshot();

    /**
     * 登记一个前缀下的函数。前缀和函数名各为一个 Lua 标识符，不能使用保留名。
     * 自动收集时先解决版本冲突，显式登记同路径可替换仓库中的容器。
     * 已发布的核心在下次成功装配前继续使用原绑定。
     *
     * @throws IllegalArgumentException 名称无效或前缀已禁用
     * @throws NullPointerException 参数为 null
     */
    void register(String prefix, LuaFunctionContainer function);

    /**
     * 宿主方法共用的本次调用参数。作为 {@link LuaCallable} 的首个形参由宿主注入，
     * 不占脚本参数位。随调用帧绑定，跨线程与导入函数保持来源，禁止跨调用缓存。
     * 传入的同名业务字段不能覆盖这些参数。
     *
     * <p>{@link Command.Watch} 与 {@link #execute(String)} 共用原始来源。
     * 监听只保留独立的来源绑定，不保留发起帧或其上下文。界面监听经原 RenderContext 投递，
     * 缺少对应转发能力时返回 UNAVAILABLE 并结束，不改投普通后端。
     */
    interface Context extends Command.Watch {

        /** 本次调用的发起端，CLIENT 或 SERVER。 */
        RunSide source();

        /** 所属调用的稳定标识，同一次调用中的多次异步等待分别关联回包。 */
        UUID callId();

        /** 仅在拥有本地 Ref 的 Lua 片段内提供，主线程及跨端接收方返回空。 */
        Optional<LuaRef> ref();

        /**
         * 公用参数 GuiKey，取自原始 {@link RenderContext#guiVmId()}。
         * 普通脚本与服务端没有该值。键用于定位实例，不能单独作为权限凭据，
         * 也不能用复用的编号重新查找来源上下文。
         */
        OptionalInt guiKey();

        /**
         * 按原始身份提交一条后端指令，供已注册的宿主调用。
         * 界面来源始终经原 {@link RenderContext#execute(String)} 投递，普通来源走所属后端。
         * 页面关闭返回 {@link BackendRegistry.Code#UNAVAILABLE}，不得改投前台界面或普通后端。
         * 跨端只传业务请求，接收端重新鉴权，不携带客户端界面身份。
         *
         * @param input 完整指令文本，不拼入界面键
         * @return 后端统一的 code、message、data 回执
         */
        CompletionStage<DataObject> execute(String input);
    }
}
