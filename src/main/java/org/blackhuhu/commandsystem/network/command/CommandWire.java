package org.blackhuhu.commandsystem.network.command;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry.Code;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandMessage.*;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandMessage;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandRoute;
import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** 只允许协议字段进入分发器。业务结果作为独立对象保留类型、空值和字段顺序。 */
public final class CommandWire {
    public static final int MAX_INPUT = 128 * 1024;
    public static final int MAX_ROUTES = 4096;
    private final DataObjectCodec objects;

    public CommandWire(DataObjectCodec objects) { this.objects = objects; }

    public DataObject encode(CommandMessage message) {
        var out = new LinkedHashMap<String, Object>();
        out.put("session", message.sessionId());
        switch (message) {
            case Open m -> {
                out.put("op", "open");
                out.put("generation", m.generation());
                out.put("epoch", m.accountEpoch());
            }
            case Catalog m -> {
                var list = new ArrayList<DataObject>();
                m.routes().forEach((id, route) -> list.add(objects.fromMap(Map.of(
                        "id", id, "module", route.moduleKey(), "template", route.template(),
                        "caller", route.caller().name(), "executor", route.executor().name(), "watch", route.watchable()))));
                out.put("op", "catalog");
                out.put("rev", m.revision());
                out.put("routes", list);
            }
            case Request m -> {
                out.put("op", "request");
                out.put("id", m.requestId());
                out.put("route", m.routeId());
                out.put("input", m.input());
                out.put("sub", m.subscriptionId());
            }
            case Reply m -> {
                out.put("op", "reply");
                out.put("id", m.requestId());
                out.put("sub", m.subscriptionId());
                out.put("rev", m.revision());
                out.put("result", m.result());
            }
            case Dirty m -> {
                out.put("op", "dirty");
                out.put("sub", m.subscriptionId());
                out.put("rev", m.revision());
            }
            case Cancel m -> {
                out.put("op", "cancel");
                out.put("sub", m.subscriptionId());
            }
            case Revoked m -> {
                out.put("op", "revoked");
                out.put("sub", m.subscriptionId());
                out.put("reason", m.reason().name());
            }
        }
        return objects.fromMap(out);
    }

    public CommandMessage decode(DataObject data) {
        UUID session = data.get("session", objects, UUID.class);
        return switch (data.get("op", objects, String.class)) {
            case "open" -> {
                require(size(data, 4));
                yield new Open(session, positive(data, "generation"), number(data, "epoch"));
            }
            case "catalog" -> {
                require(size(data, 4));
                List<?> entries = data.get("routes", objects, List.class);
                require(entries.size() <= MAX_ROUTES);
                var routes = new LinkedHashMap<UUID, CommandRoute>();
                for (var entry : entries) {
                    if (!(entry instanceof Value field) || !DataTypes.OBJECT.equals(field.type()))
                        throw new IllegalArgumentException("非法指令路由字段");
                    var item = objects.toJava(field, DataObject.class);
                    require(size(item, 6));
                    var route = new CommandRoute(text(item, "module", 1024), text(item, "template", 8192),
                            Side.valueOf(item.get("caller", objects, String.class)), Side.valueOf(item.get("executor", objects, String.class)),
                            item.get("watch", objects, Boolean.class));
                    require(route.caller() != route.executor() && route.caller() != Side.COMMON
                            && route.executor() != Side.COMMON && routes.put(item.get("id", objects, UUID.class), route) == null);
                }
                yield new Catalog(session, positive(data, "rev"), Map.copyOf(routes));
            }
            case "request" -> {
                require(size(data, 6));
                long id = positive(data, "id"), sub = number(data, "sub");
                require(sub <= id);
                yield new Request(session, id, data.get("route", objects, UUID.class), text(data, "input", MAX_INPUT), sub);
            }
            case "reply" -> {
                require(size(data, 6));
                long id = positive(data, "id"), sub = number(data, "sub"), rev = number(data, "rev");
                var result = data.get("result", objects, DataObject.class);
                require(sub <= id && (rev == 0 || sub != 0 && Code.SUCCESS.name().equals(result.get("code", objects, String.class))));
                yield new Reply(session, id, sub, rev, result);
            }
            case "dirty" -> {
                require(size(data, 4));
                yield new Dirty(session, positive(data, "sub"), positive(data, "rev"));
            }
            case "cancel" -> {
                require(size(data, 3));
                yield new Cancel(session, positive(data, "sub"));
            }
            case "revoked" -> {
                require(size(data, 4));
                var reason = Code.valueOf(data.get("reason", objects, String.class));
                require(reason == Code.FORBIDDEN || reason == Code.COMMAND_DISABLED || reason == Code.UNAVAILABLE);
                yield new Revoked(session, positive(data, "sub"), reason);
            }
            default -> throw new IllegalArgumentException("未知指令消息");
        };
    }

    private static boolean size(DataObject data, int count) { return data.values().size() == count; }

    private String text(DataObject data, String key, int max) {
        String text = data.get(key, objects, String.class);
        require(!text.isBlank() && text.getBytes(StandardCharsets.UTF_8).length <= max);
        return text;
    }

    private long number(DataObject data, String key) {
        long value = data.get(key, objects, Long.class);
        require(value >= 0);
        return value;
    }

    private long positive(DataObject data, String key) {
        long value = number(data, key);
        require(value > 0);
        return value;
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("指令消息结构无效");
    }
}
