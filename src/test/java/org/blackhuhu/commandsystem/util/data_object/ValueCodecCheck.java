package org.blackhuhu.commandsystem.util.data_object;

import net.minecraft.core.BlockPos;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.api.data.codec.LuaDataCodec;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.data_object.codec.DataCodecRegistry;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.LuaValue;
import org.squiddev.cobalt.ValueFactory;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromBytes;
import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromJava;
import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromLua;
import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromMap;
import static org.blackhuhu.commandsystem.util.data_object.ValueContainer.of;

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

    private static DataCodecRegistry codec(Wire wire) {
        var registry = new DataCodecRegistry();
        registry.registerJava(TYPE, wire);
        registry.freeze();
        return registry;
    }

    public static void run() throws Exception {
        var first = new Wire();
        var second = new Wire();
        var a = codec(first);
        var b = codec(second);
        var pos = new Position(1);
        var value = fromJava(a, pos);
        var data = new DataObject(Map.of("p", value));
        check(data.get("p").orElseThrow().toJava(Position.class) == pos && first.writes.get() == 0,
                "创建和读取 Java 原值时提前编码");
        pos.x = 99;
        var restored = a.objectCodec().decode(a.objectCodec().encode(data, a), a);
        check(first.reads.get() == 0 && second.reads.get() == 0, "协议解包调用了业务解码器");
        var decoded = of(restored.get("p").orElseThrow().current()).readJava(b, Position.class);
        check(decoded.x == 99 && first.reads.get() == 0 && second.reads.get() == 1, "没有采用传入的编解码器");
        decoded.x = 8;
        var cached = restored.get("p").orElseThrow();
        var prior = cached.current();
        check(of(cached.current()).readJava(b, Position.class).x == 99 && second.reads.get() == 2 && cached.current() == prior,
                "没有复制能力时应复用节点并用本次转换器独立解码");
        check(of(restored.get("p").orElseThrow().current()).readJava(a, Position.class).x == 99 && first.reads.get() == 1, "Java 副本写穿快照");
        var input = new byte[]{4};
        var bytes = fromBytes(a, TYPE, input);
        input[0] = 5;
        check(of(bytes).readJava(a, Position.class).x == 4 && first.writes.get() == 1, "输入隔离或重复编码");
        var builtins = DataObjectTypeRegister.shared();
        var current = cached.current();
        check(of(current).readJava(builtins, Position.class) == null && cached.current() == current,
                "缺少转换器时不能借用另一注册表的 Java 节点或重置入口");
        check(of(cached.current()).encode(builtins)[0] == 99, "未知类型应保留原始二进制");
        var ref = data.withLocal("p", pos);
        check(ref.get("p").orElseThrow().toJava(Position.class) == pos && second.reads.get() == 2, "本地字段调用了转换器");
        ValueContainerCheck.run(builtins);
        ValueRingCheck.run(builtins);
        lua(builtins);
        concurrentReads(false);
        concurrentReads(true);
        System.out.println("ValueCodecCheck OK");
    }

    private static void lua(DataCodecRegistry codec) {
        var local = new Object();
        var child = fromMap(codec, Map.of("number", 7, "pos", BlockPos.ZERO)).withLocal("hidden", local);
        var pos = child.get("pos").orElseThrow();
        check(pos.toBytes() != null, "方块坐标应支持二进制转换");
        var bytes = pos.current();
        check(pos.toLua() == null && pos.current() == bytes, "缺少 Lua 转换器时应保留字节入口");
        var root = fromMap(codec, Map.of("child", child, "items", List.of(BlockPos.ZERO, child))).withLocal("runtime", local);
        var table = (LuaTable) of(fromJava(codec, root)).toLua();
        var nested = (LuaTable) table.rawget("child");
        var items = (LuaTable) table.rawget("items");
        check(table.rawget("runtime").isNil() && nested.rawget("hidden").isNil() && nested.rawget("pos").isNil()
                && nested.rawget("number").toInteger() == 7 && pos.toJava(BlockPos.class).equals(BlockPos.ZERO),
                "Lua 表应仅省略不支持的字段，保留 Java 原值");
        check(items.rawget(1).isNil() && ((LuaTable) items.rawget(2)).rawget("number").toInteger() == 7,
                "跳过不支持的列表元素后不能移动下标");
        var luaOnly = of(fromLua(codec, bytes.type(), ValueFactory.valueOf(1)));
        check(luaOnly.toBytes() == null && luaOnly.toJava(BlockPos.class) == null && luaOnly.toLua().toInteger() == 1,
                "缺少源编码器时只能读取原始 Lua 数据");
        check(of(fromJava(codec, null)).toLua().isNil(), "显式空值应保留 Lua nil");
        var invalid = of(fromBytes(codec, DataTypes.LONG, new byte[1]));
        reject(() -> invalid.toJava(Long.class));
        reject(invalid::toLua);
        var source = new LuaTable();
        source.rawset("n", ValueFactory.valueOf(12));
        var field = fromLua(codec, DataTypes.OBJECT, source);
        source.rawset("n", ValueFactory.valueOf(13));
        ((LuaTable) of(field).toLua()).rawset("n", ValueFactory.valueOf(14));
        check(((LuaTable) of(field).toLua()).rawget("n").toInteger() == 12, "Lua 输入或返回值未隔离");
        check(codec.objectCodec().decode(of(field).toBytes(), codec).get("n").orElseThrow().toJava(Long.class) == 12L, "Lua 表二进制往返");
        source.rawset("cycle", source);
        reject(() -> fromLua(codec, DataTypes.OBJECT, source));
        check(of(fromLua(codec, DataTypes.LONG, ValueFactory.valueOf(42))).toJava(Long.class) == 42L, "Lua 转 Java");
        check(of(fromJava(codec, 43L)).toLua().toInteger() == 43, "Java 转 Lua");
        reject(() -> of(fromJava(codec, Long.MAX_VALUE)).toLua());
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
        var codec = registry;
        var field = fromLua(codec, TYPE, ValueFactory.valueOf(1));
        var data = new DataObject(Map.of("p", field));
        var slow = CompletableFuture.supplyAsync(() -> keyed
                ? of(data.get("p").orElseThrow().current()).readJava(codec, Position.class).x : (int) of(field).encode(codec)[0]);
        try {
            check(entered.await(5, TimeUnit.SECONDS), "没有开始转换");
            data.put("p", fromBytes(codec, TYPE, new byte[]{2}));
            var current = data.get("p").orElseThrow().current();
            check(current != field && current.forward() == current, "并发写入没有断链");
            check(of(current).encode(codec)[0] == 2 && of(current).readLua(codec).toInteger() == 2, "新内容被在途转换阻塞或覆盖");
        } finally {
            release.countDown();
        }
        check(slow.get(5, TimeUnit.SECONDS) == 1 && of(data.get("p").orElseThrow().current()).encode(codec)[0] == 2, "过期转换覆盖了新内容");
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
