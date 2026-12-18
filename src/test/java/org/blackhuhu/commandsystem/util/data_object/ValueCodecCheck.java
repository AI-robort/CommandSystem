package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.api.data.codec.LuaDataCodec;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.data_object.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.util.data_object.codec.DataObjectCodec;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.LuaValue;
import org.squiddev.cobalt.ValueFactory;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** 同一字段交给不同的调用方，转换规则仅取决于本次传入的编解码器。 */
public final class ValueCodecCheck {
    private static final DataType TYPE = new DataType("check:mutable", 2);

    private static final class Position {
        int x;
        Position(int x) { this.x = x; }
    }

    private static final class Wire implements JavaDataCodec<Position> {
        final AtomicInteger reads = new AtomicInteger();
        final AtomicInteger writes = new AtomicInteger();
        public Class<Position> javaType() { return Position.class; }
        public byte[] encodeJava(Position value) { writes.incrementAndGet(); return new byte[]{(byte) value.x}; }
        public Position decodeJava(byte[] bytes) { reads.incrementAndGet(); return new Position(bytes[0]); }
    }

    private static DataObjectCodec codec(Wire wire) {
        var registry = new DataCodecRegistry();
        registry.registerJava(TYPE, wire);
        registry.freeze();
        return new DataObjectCodec(registry, DataObjectCodec.DEFAULT_LIMITS);
    }

    public static void run() throws Exception {
        var first = new Wire();
        var second = new Wire();
        var a = codec(first);
        var b = codec(second);
        var pos = new Position(1);
        var value = a.fromJava(pos);
        var data = new DataObject(Map.of("p", value));
        pos.x = 99;
        check(first.writes.get() == 1 && data.get("p").orElseThrow() == value, "创建或取字段时额外转换");
        var restored = a.decode(a.encode(data));
        check(first.reads.get() == 0 && second.reads.get() == 0, "协议解包调用了业务解码器");
        var decoded = restored.get("p", b, Position.class);
        check(decoded.x == 1 && first.reads.get() == 0 && second.reads.get() == 1, "没有采用传入的编解码器");
        decoded.x = 8;
        check(restored.get("p", a, Position.class).x == 1 && first.reads.get() == 1, "Java 副本写穿快照");
        var input = new byte[]{4};
        var bytes = a.fromBytes(TYPE, input);
        input[0] = 5;
        check(a.toJava(bytes, Position.class).x == 4 && first.writes.get() == 1, "输入隔离或重复编码");
        var builtins = DataObjectTypeRegister.builtins().create();
        reject(() -> data.get("p", builtins, Position.class));
        check(builtins.toBytes(value)[0] == 1, "未知类型应保留原始二进制");
        var ref = data.withLocal("p", pos);
        check(ref.get("p", b, Position.class) == pos && second.reads.get() == 1, "本地字段调用了转换器");
        ValueRingCheck.run(builtins);
        lua(builtins);
        concurrentReads(false);
        concurrentReads(true);
        System.out.println("ValueCodecCheck OK");
    }

    private static void lua(DataObjectCodec codec) {
        var local = new Object();
        var child = codec.fromMap(Map.of("number", 7)).withLocal("hidden", local);
        var root = codec.fromMap(Map.of("child", child, "items", List.of(child))).withLocal("runtime", local);
        var table = (LuaTable) codec.toLua(codec.fromJava(root));
        check(table.rawget("runtime").isNil() && ((LuaTable) table.rawget("child")).rawget("hidden").isNil(),
                "Lua 表泄漏本地字段");
        var source = new LuaTable();
        source.rawset("n", ValueFactory.valueOf(12));
        var field = codec.fromLua(DataTypes.OBJECT, source);
        source.rawset("n", ValueFactory.valueOf(13));
        ((LuaTable) codec.toLua(field)).rawset("n", ValueFactory.valueOf(14));
        check(((LuaTable) codec.toLua(field)).rawget("n").toInteger() == 12, "Lua 输入或返回值未隔离");
        check(codec.decode(codec.toBytes(field)).get("n", codec, Long.class) == 12L, "Lua 表二进制往返");
        source.rawset("cycle", source);
        reject(() -> codec.fromLua(DataTypes.OBJECT, source));
        check(codec.toJava(codec.fromLua(DataTypes.LONG, ValueFactory.valueOf(42)), Long.class) == 42L, "Lua 转 Java");
        check(codec.toLua(codec.fromJava(43L)).toInteger() == 43, "Java 转 Lua");
        reject(() -> codec.toLua(codec.fromJava(Long.MAX_VALUE)));
    }

    private static void concurrentReads(boolean keyed) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var registry = new DataCodecRegistry();
        registry.registerJava(TYPE, new Wire());
        registry.registerLua(TYPE, new LuaDataCodec() {
            public LuaValue decodeLua(byte[] bytes) { return ValueFactory.valueOf(bytes[0]); }
            public byte[] encodeLua(LuaValue value) {
                entered.countDown();
                try { check(release.await(5, TimeUnit.SECONDS), "转换超时"); }
                catch (InterruptedException error) { throw new AssertionError(error); }
                return new byte[]{(byte) value.toInteger()};
            }
        });
        registry.freeze();
        var codec = new DataObjectCodec(registry, DataObjectCodec.DEFAULT_LIMITS);
        var field = codec.fromLua(TYPE, ValueFactory.valueOf(1));
        var data = new DataObject(Map.of("p", field));
        var slow = CompletableFuture.supplyAsync(() -> keyed
                ? data.get("p", codec, Position.class).x : (int) codec.toBytes(field)[0]);
        try {
            check(entered.await(5, TimeUnit.SECONDS), "没有开始转换");
            data.put("p", codec.fromBytes(TYPE, new byte[]{2}));
            var current = data.get("p").orElseThrow();
            check(current != field && current.forward() == current, "并发写入没有断链");
            check(codec.toBytes(current)[0] == 2 && codec.toLua(current).toInteger() == 2, "新内容被在途转换阻塞或覆盖");
        } finally {
            release.countDown();
        }
        check(slow.get(5, TimeUnit.SECONDS) == 1 && codec.toBytes(data.get("p").orElseThrow())[0] == 2, "过期转换覆盖了新内容");
    }

    private static void reject(Runnable action) {
        try { action.run(); }
        catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("应拒绝非法值");
    }

    private static void check(boolean success, String description) {
        if (!success) throw new AssertionError(description);
    }
}
