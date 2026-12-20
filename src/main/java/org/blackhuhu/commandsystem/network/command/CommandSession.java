package org.blackhuhu.commandsystem.network.command;

import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Part;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.network.ObjectParts;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.data_object.transport.DataObjectTransfer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import static org.blackhuhu.commandsystem.network.command.CommandWire.*;

/** 一条真实连接对应一个会话。收发、计时与请求配对都在所属逻辑端的主线程运行。 */
public final class CommandSession implements AutoCloseable {
    private static final long TIMEOUT = TimeUnit.SECONDS.toNanos(30);
    private static final int MAX_ROOTS = 1024;
    private static final int REPLAY_WINDOW = 4096;
    private final DataObjectTransfer packets;
    private final Consumer<Part> output;
    private final BooleanSupplier connected;
    private final LongSupplier clock;
    private final BiFunction<CommandExchange, byte[], CommandExchange.Receiver> incoming;
    private final Map<Long, CommandExchange> exchanges = new HashMap<>();
    private final Set<Long> recent = new HashSet<>();
    private long highWater;
    private long nextRoot;
    private UUID token;
    private Reply lastReply;
    private boolean closed;
    private final UUID player;
    private final Side side;

    // 仅保留本连接最近一次应答的编码快照。其他重复请求仍由各根的已受理编号去重。
    private record Reply(long root, int id, DataObject request, List<Part> parts) {}

    public CommandSession(UUID player, Side side, BooleanSupplier connected, Consumer<Part> output, LongSupplier clock,
                          BiFunction<CommandExchange, byte[], CommandExchange.Receiver> incoming) {
        this.player = player;
        this.side = side;
        this.connected = connected;
        this.output = output;
        this.clock = clock;
        this.incoming = incoming;
        var codec = DataObjectTypeRegister.shared();
        packets = new DataObjectTransfer(codec, ObjectParts.limits(codec));
    }

    public UUID player() { return player; }
    public Side side() { return side; }
    public boolean live() { return !closed && connected.getAsBoolean(); }

    public void bind() {
        if (side != Side.SERVER || token != null) throw new IllegalStateException("只能由服务端绑定一次");
        token = UUID.randomUUID();
        send(packet("bind", token, 0, 0));
    }

    /** 仅在首次跨端时占用连接。正序号由客户端发起，负序号由服务端发起。 */
    public CommandExchange open(CommandExchange.Receiver receiver, byte[] history) {
        if (!live() || token == null || exchanges.size() >= MAX_ROOTS) return null;
        long root = ++nextRoot * (side == Side.CLIENT ? 1 : -1);
        var exchange = new CommandExchange(this, root, history, clock.getAsLong());
        exchange.attach(receiver);
        exchanges.put(root, exchange);
        return exchange;
    }

    DataObject message(String kind, long root, int id) {
        return packet(kind, token, root, id);
    }

    void send(DataObject message) {
        if (!live()) throw new IllegalStateException("指令连接已关闭");
        packets.split(message).forEach(output);
    }

    void respond(long root, int id, DataObject request, DataObject result) {
        if (!live()) return;
        var parts = new ArrayList<Part>();
        packets.split(result).forEach(parts::add);
        lastReply = new Reply(root, id, request, parts);
        parts.forEach(output);
    }

    void replay(long root, int id, DataObject request) {
        var reply = lastReply;
        if (reply != null && reply.root == root && reply.id == id && reply.request.equals(request))
            reply.parts.forEach(output);
    }

    void forget(long root) {
        exchanges.remove(root);
        if (lastReply != null && lastReply.root == root) lastReply = null;
    }

    public void receive(Part part) {
        if (!live()) return;
        try {
            packets.accept(part).ifPresent(this::accept);
        } catch (IllegalArgumentException | java.util.NoSuchElementException | ArithmeticException malformed) {
            // 单条格式错误的消息不能结束其他请求。
        }
    }

    private void accept(DataObject message) {
        var session = field(message, "session", UUID.class);
        var kind = field(message, "kind", String.class);
        if (side == Side.CLIENT && token == null && kind.equals("bind")) {
            token = session;
            return;
        }
        if (!session.equals(token)) return;
        long root = field(message, "root", Long.class);
        int id = number(message, "id");
        if (root == 0 || root == Long.MIN_VALUE || id < -1024 || id > 1024) return;
        var exchange = exchanges.get(root);
        if (exchange == null) {
            if (!kind.equals("call") || (root > 0) != (side == Side.SERVER) || message.get("history").isEmpty()) return;
            long serial = Math.abs(root);
            if (serial <= highWater - REPLAY_WINDOW || !recent.add(serial)) return;
            highWater = Math.max(highWater, serial);
            recent.removeIf(n -> n <= highWater - REPLAY_WINDOW);
            if (exchanges.size() >= MAX_ROOTS) {
                send(message("busy", root, id));
                return;
            }
            exchange = new CommandExchange(this, root, null, clock.getAsLong());
            var receiver = incoming.apply(exchange, field(message, "history", byte[].class));
            exchange.attach(receiver);
            exchanges.put(root, exchange);
        }
        if (exchange.expired(clock.getAsLong(), TIMEOUT)) exchange.abort("TIMEOUT");
        else exchange.receive(kind, id, message);
    }

    public void tick() {
        if (!live()) {
            close();
            return;
        }
        packets.expire();
        long now = clock.getAsLong();
        for (var exchange : List.copyOf(exchanges.values()))
            if (exchange.expired(now, TIMEOUT)) exchange.abort("TIMEOUT");
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        packets.close();
        for (var exchange : List.copyOf(exchanges.values())) exchange.abort("DISCONNECTED");
        lastReply = null;
        recent.clear();
    }
}
