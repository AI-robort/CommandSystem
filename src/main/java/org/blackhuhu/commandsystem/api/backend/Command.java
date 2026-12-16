package org.blackhuhu.commandsystem.api.backend;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.command.CommandFrame;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandRoute;
import org.blackhuhu.commandsystem.api.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.concurrent.CompletionStage;

/**
 * {@link BackendMethod} 的公开指令，版本跟随所属类。调用端与执行端不同时需要转发桩。
 * 指令方法接收 DataObject，返回业务快照 DataObject 或 CompletionStage&lt;DataObject&gt;。
 * {@link BackendRegistry#execute(String)} 将业务快照放在结果的 {@code data} 字段中，
 * 统一填写 {@code code} 和 {@code message}。无需业务数据时返回空快照。
 *
 * <p>支持监听的只读查询在 DataObject 后声明 {@link DirtyMarkTransfer}。
 * 普通执行时传 null，监听时传入调用方的标记，查询将它交给实际读取的数据源。
 * 该参数由宿主注入，不参与模板匹配。修改数据的指令不能声明此参数，避免刷新时重复写入。
 *
 * <p>客户端本地指令可在 DataObject 前声明
 * {@link org.blackhuhu.commandsystem.api.gui_vm.RenderContext}。宿主注入发起指令的界面上下文，
 * 不占用模板参数。缺少来源界面时返回 {@link BackendRegistry.Code#FORBIDDEN}，
 * 来源已失效时返回 {@link BackendRegistry.Code#UNAVAILABLE}，均不执行该方法。
 * 跨层指令由处理方法按目标层的注册键取得客户端的
 * {@link org.blackhuhu.commandsystem.api.gui_vm.RenderLayerStore}，使用注入的原上下文提交数据。
 * 存储按原界面实例键定位记录并校验归属。缺层或来源失效时停止投递，不能选择其他界面。
 * 同名业务字段不能覆盖 guiVmId，跨端请求也不传递客户端界面身份。
 *
 * <p>宿主为每次调用创建带来源的 {@link CommandFrame}。
 * 指令可在 DataObject 前声明帧参数，同步操作可使用 {@link CommandFrame#database()} 申请句柄。
 * 数据库自动将当前帧交给签发方法，按请求分别筛选每条桥的授权范围。指令无需列出数据库路径。
 * 帧参数不占模板参数，不与其他注入上下文混用。现有客户端指令签名保留。
 * 使用帧的异步业务须通过 {@link CommandFrame#afterCommit} 交付后续结果。
 *
 * <p>跨端声明见 {@link CommandRoute}。仍从同一个 execute 入口发起，不增加业务网络注解。
 * 执行端只接受明确允许对端发起的本地方法。RenderContext 只能用于客户端本地调用，
 * ServerDatabaseRegistry 只能由服务端根据原始连接绑定。两个方向都禁止从网络恢复宿主对象。
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface Command {
    /** 后端和界面上下文提供的可监听指令入口。 */
    @FunctionalInterface
    interface Watch {
        /**
         * 以原始来源执行一次指令，回执、权限与 {@link BackendRegistry#execute(String)} 一致。
         * 非空标记仅对声明了监听参数的查询生效，普通指令只执行一次。
         * 每次刷新都复核原绑定和原查询入口，禁止改投替换后的指令或其他界面。
         * 跨端刷新通知只传订阅编号和变更序号。两端分别持有自己的标记，回调留在调用端。
         * 首次查询和每次实际刷新分别接收一次完整回执，通知本身不调用业务回调。
         *
         * @param input 完整指令文本
         * @param dirty 调用方持有的标记，null 表示只取本次结果
         * @return 本次读取的统一回执
         */
        CompletionStage<DataObject> execute(String input, DirtyMarkTransfer dirty);
    }

    /**
     * 完整指令模板，例如 {@code unit move [targets] {options} <speed:double>}。
     * 固定词参与路径匹配。占位符名称作为参数快照的字段名，同一模板内必须唯一。
     *
     * <p>{@code [名称]} 接收 JSON 数组，{@code {名称}} 接收 JSON 对象。
     * 括号只约束外层容器。列表按原顺序保留各元素的类型，可混合数字、字符串、
     * 布尔值、列表和映射。映射使用字符串键，各字段的值也可具有不同类型。
     * 空列表和空映射分别写作 {@code []} 和 {@code {}}。
     *
     * <p>{@code <名称:类型>} 可指定 {@code string}、{@code boolean}、{@code long}
     * 或 {@code double}。原有的 {@code <名称:list>} 和 {@code <名称:object>} 分别等价于
     * {@code [名称]} 和 {@code {名称}}。省略类型的 {@code <名称>} 沿用自动解析规则，
     * 普通词按字符串传递，JSON 数组和对象分别转为列表和子对象。
     *
     * @see BackendRegistry#registerCommand
     */
    String template();

    /**
     * 允许发起调用的逻辑端，只接受 {@link Side#CLIENT} 或 {@link Side#SERVER}。
     * 与 {@link BackendMethod#side()} 共同决定方向。不能用请求内的字段改变任一端。
     */
    Side side();
}
