package org.blackhuhu.commandsystem.api.backend;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.command.CommandDispatcher;
import org.blackhuhu.commandsystem.api.backend.command.CommandFrame;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandChannel;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandMessage;
import org.blackhuhu.commandsystem.api.module.Module;
import org.blackhuhu.commandsystem.api.module.ModuleHandle;

import java.lang.invoke.MethodHandle;
import java.util.concurrent.CompletionStage;

/**
 * 后端注册表。注册桥按模块键登记后端模块，逐条登记指令并建立路径。
 * {@link #init(DataObject)} 只更新模块的初始化快照。首次初始化成功后，
 * 指令的登记、替换和注销立即生效，后续初始化不会恢复失效的入口。
 * 同一模块的本地指令共用模块句柄，释放后再调用时可通过该句柄重建实例。
 * 由宿主绑定调用来源。GuiVM 发出的本地指令自动携带来源实例身份，跨端请求在接收端重新鉴权。
 */
public interface BackendRegistry extends Module {
    /**
     * 跨端指令宿主扩展。由逻辑端宿主接入真实连接，不向脚本或业务参数开放。
     * 客户端和集成服务端使用独立通道，调用方式与独立服务器一致。
     */
    interface Networked extends BackendRegistry {
        /**
         * 连接协商成功后建立本代通道。服务端分配 Open 并先发给客户端，客户端只接受
         * 当前服务端连接的 Open。双方都从本端选版结果生成清单，核对后安装转发入口。
         * 同连接、同代次的重复建立返回原通道，更换绑定先关闭旧通道。不同玩家相互独立。
         *
         * @param binding 由服务端确定并经本端核对的会话和绑定版本
         * @param peer 固定在原连接及其监听器上的网络适配器
         * @return 仅服务于此连接与绑定的指令通道
         * @throws IllegalStateException 后端尚未初始化或已关闭
         * @throws SecurityException 连接已失效、会话倒退或绑定不匹配
         */
        CommandChannel connect(CommandMessage.Open binding, CommandChannel.Peer peer);
    }

    /**
     * 逻辑服务端宿主持有此扩展，客户端和普通业务模块不持有分发权限。
     * 同一服务端的真实玩家、虚拟玩家和系统共用该分发器。
     */
    interface Server extends BackendRegistry {
        /** 取得当前逻辑服务端的指令分发器，宿主负责随本服生命周期关闭。 */
        CommandDispatcher dispatcher();
    }

    /** 指令结果的 code 字段使用枚举名称字符串。调用方按 code 判断结果，message 只供展示。 */
    enum Code {
        /** 指令执行成功。 */
        SUCCESS,
        /** 输入为空或无法正确分词。 */
        SYNTAX,
        /** 没有完整匹配的指令。 */
        UNKNOWN_COMMAND,
        /** 指令已注销或所属模块已被替换，原路径仍保留。 */
        COMMAND_DISABLED,
        /** 匹配成功，但参数不符合模板。 */
        INVALID_ARGUMENT,
        /** 当前来源无权调用该指令。 */
        FORBIDDEN,
        /** 后端或通道不可用、模块初始化失败，或等待超时。跨端超时不能证明业务尚未提交。 */
        UNAVAILABLE,
        /** 指令方法抛出异常、异步执行失败或未返回有效的业务快照。 */
        EXECUTION_FAILED,
        /** 后端内部故障。 */
        INTERNAL
    }

    /**
     * 登记本端选定的 {@link BackendMethod} 实现。已初始化的后端会将最近一次成功的
     * 初始化快照传给新句柄，未加载的模块仍保持懒加载。
     * 同键登记使该键的旧指令全部失效，注册桥随后逐条登记新指令。
     * 已开始的调用仍使用原来的方法和模块句柄。
     *
     * @param key 类上 {@link BackendMethod#key()} 声明的模块键，例如 {@code units}
     * @param handle 当前逻辑端为该模块创建的句柄
     * @throws NullPointerException 任一参数为 null
     * @throws IllegalArgumentException 键为空白
     */
    void registerBackendMethod(String key, ModuleHandle<?> handle);

    /**
     * 登记时解析 {@link Command#template()} 的固定词、占位符名称、位置和类型。
     * 固定词和占位符位置相同的模板视为同一路径，参数名和类型仅用于绑定和校验。
     * 登记时建立路径，允许覆盖失效入口，重复登记仍有效的路径会发生冲突。
     * 缺少所属模块或接收类型不匹配的本地方法不参与匹配。转发入口可独立登记。
     *
     * <p>每个终点保存模块键和方法句柄。执行端按模块键查找本端登记的模块句柄，
     * 再通过 {@link ModuleHandle#invoke} 取得当前实例并调用对应方法。
     * 本地方法返回业务快照，由执行端统一组装结果。转发方法返回执行端的完整结果，
     * 调用端直接传递，避免重复包装或将远端错误当作成功。
     *
     * <p>指令帧契约要求手工登记和注解登记执行相同的签名及权限检查。
     * {@link CommandFrame} 由执行端创建。转发入口不能提供帧或指定授权结果。
     * 数据访问权限在数据库签发句柄时按桥筛选。替换指令后，旧订阅不得改投新方法。
     *
     * <p>只有两端声明一致且调用端与执行端不同的公开方法才生成转发入口。
     * 手工登记本地方法或方法句柄不会自动开放网络调用。转发桩从原调用上下文取得完整输入，
     * 只向本次绑定的 {@link CommandChannel#send} 提交，禁止将未知指令广播到对端尝试。
     *
     * @param template 注解声明的完整模板，例如 {@code unit move [targets] {options} <speed:double>}
     * @param moduleKey 所属模块的 {@link BackendMethod#key()}，调用端和执行端使用同一个键
     * @param method 本端的指令入口，执行端登记未绑定的实例方法，跨端调用方登记转发方法
     * @throws NullPointerException 任一参数为 null
     * @throws IllegalArgumentException 模板无效、参数类型未知、参数名重复、路径冲突、模块键为空白或方法签名无效
     */
    void registerCommand(String template, String moduleKey, MethodHandle method);

    /**
     * 按登记时的完整模板注销一条指令。忽略首尾空白和词间多余空白，参数名和类型须一致。
     * 列表和映射的简写与对应的显式类型写法等价。
     * 仅将对应入口标记为失效，保留路径、共享前缀和下级指令。
     * 已开始的调用可继续完成，所属模块及其句柄仍保留。
     *
     * @param template 登记时使用的完整指令模板
     * @return 本次禁用入口时为 true，模板未登记或已失效时为 false
     * @throws NullPointerException 模板为 null
     * @throws IllegalArgumentException 模板为空白或格式无效
     */
    boolean unregisterCommand(String template);

    /**
     * 匹配整条输入。优先尝试固定词，后续匹配失败时回退到参数分支。
     * 完整命中失效入口时返回 {@link Code#COMMAND_DISABLED}，不回退到参数分支，
     * 不绑定参数也不加载模块。没有匹配路径时返回 {@link Code#UNKNOWN_COMMAND}。
     * 命中有效入口后，按登记时确定的类型转换并校验各参数，按参数名组装 {@link DataObject}。
     * 参数转换失败时返回 {@link Code#INVALID_ARGUMENT}，不触发模块加载。
     * 每次匹配成功都由宿主创建带来源的帧，核验来源、发起端和入口后才加载业务模块。
     * 账户写入须在提交时复核当前绑定和目标归属。异步切换线程时保留原调用身份。
     * 服务端指令帧的授权、提交和失败处理见 {@link CommandDispatcher#execute}。
     * 缺少宿主绑定时不能从文本推断来源或自动取得系统身份。
     *
     * <p>成功与失败都以 {@link DataObject} 正常完成。结果固定包含三个字段。
     * <ul>
     *     <li>{@code code} 为 {@link Code} 的名称字符串，仅 {@code SUCCESS} 表示成功。</li>
     *     <li>{@code message} 为可公开的说明，成功时为空字符串。内部异常及堆栈不传给调用方。</li>
     *     <li>{@code data} 成功时为指令返回的业务快照，失败时为显式空值。业务快照可含同名字段。</li>
     * </ul>
     * 首次初始化前返回 {@link Code#UNAVAILABLE}。指令方法的同步异常和异步失败均转换为
     * {@link Code#EXECUTION_FAILED}。调用方无需捕获执行异常来判断指令状态。
     *
     * <p>每次调用只接收一条结果。支持监听的后端通过 {@link Command.Watch} 接收脏标记。
     *
     * @param input 包含全部参数的完整指令文本，列表和映射分别使用 JSON 数组和对象表示
     * @return 异步完成的统一指令结果，调用方可用 {@code result.get("code").orElseThrow().toJava(String.class)} 读取状态
     */
    CompletionStage<DataObject> execute(String input);
}
