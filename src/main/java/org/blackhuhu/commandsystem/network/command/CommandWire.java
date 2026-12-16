package org.blackhuhu.commandsystem.network.command;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.backend.BackendRegistry.Code;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandMessage;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandMessage.*;
import org.blackhuhu.commandsystem.api.backend.command.transport.CommandRoute;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.util.Side;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** 只允许协议字段进入分发器。业务结果作为独立对象保留类型、空值和字段顺序。 */
public final class CommandWire {
    public static final int MAX_INPUT = 128 * 1024;
    public static final int MAX_ROUTES = 4096;
    private final DataObjectCodec objects;

    public CommandWire(DataObjectCodec objects) { this.objects = objects; }

    public DataObject encode(CommandMessage message) {
        var out = objects.builder().put("session", message.sessionId());
        return switch (message) {
            case Open m -> out.put("op", "open").put("generation", m.generation())
                    .put("epoch", m.accountEpoch()).put("pack", m.packVersion()).build();
            case Catalog m -> {
                var list = new ArrayList<DataObject>();
                m.routes().forEach((id, route) -> list.add(objects.builder().put("id", id)
                        .put("module", route.moduleKey()).put("template", route.template())
                        .put("caller", route.caller().name()).put("executor", route.executor().name())
                        .put("watch", route.watchable()).build()));
                yield out.put("op", "catalog").put("rev", m.revision()).put("routes", list).build();
            }
            case Request m -> out.put("op", "request").put("id", m.requestId()).put("route", m.routeId())
                    .put("input", m.input()).put("sub", m.subscriptionId()).build();
            case Reply m -> out.put("op", "reply").put("id", m.requestId()).put("sub", m.subscriptionId())
                    .put("rev", m.revision()).put("result", m.result()).build();
            case Dirty m -> out.put("op", "dirty").put("sub", m.subscriptionId()).put("rev", m.revision()).build();
            case Cancel m -> out.put("op", "cancel").put("sub", m.subscriptionId()).build();
            case Revoked m -> out.put("op", "revoked").put("sub", m.subscriptionId()).put("reason", m.reason().name()).build();
        };
    }

    public CommandMessage decode(DataObject data) {
        UUID session = data.get("session", UUID.class);
        return switch (data.getString("op")) {
            case "open" -> {
                require(size(data, 5));
                yield new Open(session, positive(data, "generation"), number(data, "epoch"), number(data, "pack"));
            }
            case "catalog" -> {
                require(size(data, 4));
                var entries = data.getList("routes");
                require(entries.size() <= MAX_ROUTES);
                var routes = new LinkedHashMap<UUID, CommandRoute>();
                for (var entry : entries) {
                    var item = objects.registry().toJava(entry, DataObject.class);
                    require(size(item, 6));
                    var route = new CommandRoute(text(item, "module", 1024), text(item, "template", 8192),
                            Side.valueOf(item.getString("caller")), Side.valueOf(item.getString("executor")),
                            item.getBoolean("watch"));
                    require(route.caller() != route.executor() && route.caller() != Side.COMMON
                            && route.executor() != Side.COMMON && routes.put(item.get("id", UUID.class), route) == null);
                }
                yield new Catalog(session, positive(data, "rev"), Map.copyOf(routes));
            }
            case "request" -> {
                require(size(data, 6));
                long id = positive(data, "id"), sub = number(data, "sub");
                require(sub <= id);
                yield new Request(session, id, data.get("route", UUID.class), text(data, "input", MAX_INPUT), sub);
            }
            case "reply" -> {
                require(size(data, 6));
                long id = positive(data, "id"), sub = number(data, "sub"), rev = number(data, "rev");
                var result = data.getObject("result");
                require(sub <= id && (rev == 0 || sub != 0 && Code.SUCCESS.name().equals(result.getString("code"))));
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
                var reason = Code.valueOf(data.getString("reason"));
                require(reason == Code.FORBIDDEN || reason == Code.COMMAND_DISABLED || reason == Code.UNAVAILABLE);
                yield new Revoked(session, positive(data, "sub"), reason);
            }
            default -> throw new IllegalArgumentException("未知指令消息");
        };
    }

    private static boolean size(DataObject data, int count) { return data.values().size() == count; }

    private static String text(DataObject data, String key, int max) {
        String text = data.getString(key);
        require(!text.isBlank() && text.getBytes(StandardCharsets.UTF_8).length <= max);
        return text;
    }

    private static long number(DataObject data, String key) {
        long value = data.getLong(key);
        require(value >= 0);
        return value;
    }

    private static long positive(DataObject data, String key) {
        long value = number(data, key);
        require(value > 0);
        return value;
    }

    private static void require(boolean condition) {
        if (!condition) throw new IllegalArgumentException("指令消息结构无效");
    }
}
