package org.blackhuhu.commandsystem.api.sub_system.html.file.scope;

import org.blackhuhu.commandsystem.util.infrastructure.MarkPool;

import java.util.Objects;

/**
 * LuaEventSource —— 联动 lua 源码装载单元：事件名 + 编号 + {@code <>} 内的 lua 源码。
 *
 * <p>创建时从 {@link MarkPool} 取一个编号并绑定到本对象；本对象同时被编译节点
 * （{@code CompiledTree.Node.events()}）与 HTML 文件的列表
 * （{@code HtmlFileNode#eventSources()}）引用，编号在它存活期间不会被回收。
 *
 * <p>生成代码页时遍历文件列表，把 {@code function <id>() <body> end} 一次性拼进本文件
 * 的 lua；节点只记录事件键对应的源码对象，用于装载事件表。
 *
 * <p>文件全量重编译时整批丢弃这些对象：节点与列表同时释放引用，对象被 GC 后编号自动
 * 归还，下一次编译重新取号。本类只持有静态编译数据，不含运行期调用入口——运行期由
 * 节点事件表按编号调 Ref 里对应的函数。
 */
public final class LuaEventSource {

    private final String eventKey;
    private final String body;
    private final int id;

    /**
     * 创建一个联动源码单元：保存事件键与函数体，并立即从编号池取号绑定到本对象。
     *
     * @param eventKey 事件键（如 "onclick"），不为 null
     * @param body     {@code <>} 内的事件 lua 源码（函数体），不为 null
     * @throws NullPointerException 任一参数为 null
     */
    public LuaEventSource(String eventKey, String body) {
        this.eventKey = Objects.requireNonNull(eventKey, "eventKey");
        this.body = Objects.requireNonNull(body, "body");
        this.id = MarkPool.next(this);
    }

    /** 事件键（属性键 = 分发键），不为 null。 */
    public String eventKey() {
        return eventKey;
    }

    /**
     * 编号池分配给本对象的编号，非负；作为代码页里的函数名 {@code id()}，
     * 事件触发时节点据此调用 Ref 中的同名函数。
     */
    public int id() {
        return id;
    }

    /** {@code <>} 内的事件 lua 源码（函数体），不为 null；拼接时包进 {@code function id() ... end}。 */
    public String body() {
        return body;
    }
}
