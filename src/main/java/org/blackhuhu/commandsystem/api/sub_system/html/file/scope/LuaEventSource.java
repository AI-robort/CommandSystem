package org.blackhuhu.commandsystem.api.sub_system.html.file.scope;

import org.blackhuhu.commandsystem.api.sub_system.html.file.CompiledFile;
import org.blackhuhu.commandsystem.api.sub_system.html.register.RegisterEvent;
import org.blackhuhu.commandsystem.api.sub_system.html.tree.page.HtmlLua;
import org.blackhuhu.commandsystem.util.infrastructure.MarkPool;

import java.util.List;
import java.util.Objects;

/**
 * 一个组件上单个内联事件的静态声明。多个节点上的同名事件分别持有自己的声明。
 *
 * <p>每个声明只向 {@link MarkPool} 取号一次。{@link CompiledTree.Node#events()} 与
 * {@link CompiledFile#eventSources()} 共享同一个源码对象。声明存活期间编号唯一，
 * 失去全部引用后编号可回收，不能用作跨版本或跨进程的持久身份。
 *
 * <p>编号的十进制字符串是该文件的内部函数键。例如编号 42 的无参事件可写成
 * {@code _ENV["42"] = function(...) onClick() end}。事件触发时把本对象交给 {@link HtmlLua}，
 * 不在模板中保存运行时闭包、界面或 Ref。
 */
public final class LuaEventSource {

    private final String eventKey;
    private final String body;
    private final List<String> params;
    private final int id;

    /** 没有声明具名形参的事件。 */
    public LuaEventSource(String eventKey, String body) {
        this(eventKey, body, List.of());
    }

    /**
     * 保存事件键、函数体和本次编译采用的形参顺序。
     *
     * @param eventKey 事件键（如 "onclick"），不为 null
     * @param body 组件事件属性中的 Lua 函数体
     * @param params 胜出事件声明的 {@link RegisterEvent#params()} 快照
     * @throws NullPointerException 任一参数为 null
     */
    public LuaEventSource(String eventKey, String body, List<String> params) {
        this.eventKey = Objects.requireNonNull(eventKey, "eventKey");
        this.body = Objects.requireNonNull(body, "body");
        this.params = List.copyOf(params);
        this.id = MarkPool.next(this);
    }

    /** 事件键（属性键 = 分发键），不为 null。 */
    public String eventKey() {
        return eventKey;
    }

    /** 编号池分配给本声明的非负编号。 */
    public int id() {
        return id;
    }

    /** 生成函数和查找函数共用的字符串键。 */
    public String functionKey() {
        return Integer.toString(id);
    }

    /** 具名形参的不可变列表，编译器和调用入口均按此顺序处理。 */
    public List<String> params() {
        return params;
    }

    /** 组件事件的原始函数体，不含外层函数声明。 */
    public String body() {
        return body;
    }
}
