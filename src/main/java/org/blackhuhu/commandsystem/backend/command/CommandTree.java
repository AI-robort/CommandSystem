package org.blackhuhu.commandsystem.backend.command;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterCommand;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.annotation.RegisterCommand.Caller;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.backend.BackendMethod;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.CallIdentity;
import org.blackhuhu.commandsystem.util.Side;

import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 一个逻辑端一棵树。参数位只决定路径，名称与类型均由终点提供。 */
public final class CommandTree {
    /** 本地实际方法与对端转发入口必须具有同一份声明。 */
    public record Route(String key, String version, String template, Side caller, Side executor) {
        public Route {
            if (key.isBlank() || caller == Side.COMMON || executor == Side.COMMON)
                throw new IllegalArgumentException("指令必须指定模块键和具体两端");
            template = CommandInput.Template.parse(template).canonical();
        }

        public List<String> path() {
            return CommandInput.Template.parse(template).path();
        }
    }

    record Target(Route route, List<CommandInput.Parameter> parameters, CommandMethod method, String location, Caller caller) {
        boolean proxy() { return method == null; }

        boolean accepts(CallIdentity identity) {
            return switch (caller) {
                case PLAYER -> identity instanceof CallIdentity.PlayerIdentity;
                case SYSTEM -> identity instanceof CallIdentity.SystemIdentity;
                case BOTH -> true;
            };
        }
    }

    private static final class Node {
        final Map<String, Node> children = new HashMap<>();
        Target target;
    }

    private final Node root = new Node();
    private final Side side;

    public CommandTree(Side side) {
        this.side = side;
    }

    public void register(Route route, Class<? extends BackendMethod> owner, Method method) {
        if (route.executor() != side) throw new IllegalArgumentException("执行端不匹配");
        var spec = method.getDeclaredAnnotation(RegisterCommand.class);
        add(route, CommandMethod.resolve(owner, method), method.toString(), spec == null ? Caller.BOTH : spec.caller());
    }

    public void registerProxy(Route route, String location, Caller caller) {
        if (route.caller() != side || route.executor() == side)
            throw new IllegalArgumentException("转发方向不匹配");
        add(route, null, location, caller);
    }

    private synchronized void add(Route route, CommandMethod method, String location, Caller caller) {
        var template = CommandInput.Template.parse(route.template());
        Node node = root;
        for (String token : template.path()) node = node.children.computeIfAbsent(token, ignored -> new Node());
        if (node.target != null) throw new IllegalArgumentException(side + " 指令路径冲突 " + route.template()
                + " / " + node.target.location + " / " + location);
        node.target = new Target(route, template.parameters(), method, Objects.requireNonNull(location), Objects.requireNonNull(caller));
    }

    /** 用显式回退栈处理长路径，完整命中后即结束，参数解析失败不会重新选路。 */
    synchronized Target match(List<String> words) {
        record Step(Node node, int index) {}
        var pending = new ArrayDeque<Step>();
        pending.push(new Step(root, 0));
        while (!pending.isEmpty()) {
            var step = pending.pop();
            Node node = step.node;
            int i = step.index;
            if (i == words.size()) {
                if (node.target != null) return node.target;
                continue;
            }
            var parameter = node.children.get(CommandInput.PARAMETER);
            var literal = node.children.get(words.get(i));
            if (parameter != null) pending.push(new Step(parameter, i + 1));
            if (literal != null) pending.push(new Step(literal, i + 1));
        }
        return null;
    }
}
