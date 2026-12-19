package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.data.ByteValue;
import org.blackhuhu.commandsystem.api.data.LuaValue;
import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.util.data_object.value.JavaValue;
import org.squiddev.cobalt.ValueFactory;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.stream.IntStream;

import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromBytes;
import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromJava;
import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromLua;
import static org.blackhuhu.commandsystem.util.data_object.ValueContainer.of;

/** 节点的方向、数量与复用必须按身份检查。同一环的节点业务内容相等。 */
public final class ValueRingCheck {
    private ValueRingCheck() {}

    public static void run(DataCodecRegistry codec) {
        for (int first = 0; first < 3; first++) {
            permutation(codec, first, (first + 1) % 3, (first + 2) % 3);
            permutation(codec, first, (first + 2) % 3, (first + 1) % 3);
        }
        insertAfterHit(codec);
        containers(codec);
        replace(codec);
        errors(codec);
        concurrent(codec);
        System.out.println("ValueRingCheck OK");
    }

    private static Value make(DataCodecRegistry codec, int kind) {
        return switch (kind) {
            case 0 -> new JavaValue<>("hello");
            case 1 -> fromBytes(codec, DataTypes.STRING, "hello".getBytes(StandardCharsets.UTF_8));
            case 2 -> fromLua(codec, DataTypes.STRING, ValueFactory.valueOf("hello"));
            default -> throw new AssertionError();
        };
    }

    private static Value convert(DataCodecRegistry codec, DataObject object, int kind) {
        var field = object.get("k").orElseThrow();
        switch (kind) {
            case 0 -> check(field.toJava(String.class).equals("hello"), "Java 值不符");
            case 1 -> check(new String(field.toBytes(), StandardCharsets.UTF_8).equals("hello"), "字节不符");
            case 2 -> check(field.toLua().toString().equals("hello"), "Lua 值不符");
            default -> throw new AssertionError();
        }
        Value current = object.get("k").orElseThrow().current();
        check(object.values().get("k") == field && field.current() == current, "转换后字段容器被替换或入口不同");
        return current;
    }

    private static void permutation(DataCodecRegistry codec, int first, int second, int third) {
        Value a = make(codec, first);
        DataObject object = new DataObject(Map.of("k", a));
        int hash = object.hashCode();
        check(a.forward() == a && a.backward() == a, "单节点需要自环");
        Value b = convert(codec, object, second);
        check(a != b && a.forward() == b && a.backward() == b && b.forward() == a && b.backward() == a,
                "两个节点必须双向互指 " + first + " → " + second);
        check(convert(codec, object, first) == a && convert(codec, object, second) == b, "两节点转换未复用");
        Value c = convert(codec, object, third);
        Value[] nodes = new Value[3];
        nodes[first] = a;
        nodes[second] = b;
        nodes[third] = c;
        check(nodes[0] instanceof org.blackhuhu.commandsystem.api.data.JavaValue<?>
                && nodes[1] instanceof ByteValue && nodes[2] instanceof LuaValue, "节点类型错误");
        triangle(a, b, c);
        for (int i = 0; i < 3; i++) {
            check(convert(codec, object, i) == nodes[i], "重复生成了节点 " + i);
            triangle(a, b, c);
            check(nodes[i].hashCode() == a.hashCode() && nodes[i].equals(a) && hash == object.hashCode(),
                    "切换节点改变了业务相等性");
        }
        check(codec.objectCodec().decode(codec.objectCodec().encode(object, codec), codec).get("k").orElseThrow().toJava(String.class).equals("hello")
                && object.get("k").orElseThrow().current() == nodes[1], "完整编码未复用字节节点");
    }

    private static void triangle(Value a, Value b, Value c) {
        check(a != b && b != c && c != a, "应有三个不同的节点");
        check(a.forward() == b && b.forward() == c && c.forward() == a, "后继顺序错误");
        check(a.backward() == c && c.backward() == b && b.backward() == a, "前驱顺序错误");
    }

    private static void insertAfterHit(DataCodecRegistry codec) {
        var java = new JavaValue<>("hello");
        var object = new DataObject(Map.of("k", java));
        var lua = convert(codec, object, 2);
        check(convert(codec, object, 0) == java, "命中旧节点时没有转动入口");
        var bytes = convert(codec, object, 1);
        triangle(java, bytes, lua);
        check(convert(codec, object, 2) == lua && convert(codec, object, 2) == lua,
                "连续读取应直接复用同一入口");
        check(of(bytes).toJava(String.class).equals("hello") && object.values().get("k").current() == java,
                "通过非入口节点命中已有表示后，字段映射未切换入口");
        check(convert(codec, object, 2) == lua, "切换入口后未复用原节点");
        reject(() -> object.get("k").orElseThrow().toJava(Long.class));
        check(object.get("k").orElseThrow().current() == lua, "失败读取不应移动入口");
        triangle(java, bytes, lua);
    }

    private static void containers(DataCodecRegistry codec) {
        var child = new DataObject();
        child.put(Map.of("name", "first", "ignored", new Object()));
        var parent = new DataObject(Map.of("child", fromJava(codec, child)));
        var java = parent.get("child").orElseThrow().current();
        var frame = fromJava(codec, parent);
        var packet = codec.objectCodec().encode(parent, codec);
        var bytes = parent.get("child").orElseThrow().current();
        check(bytes instanceof ByteValue && bytes.forward() == java && bytes.backward() == java,
                "整体编码没有更新子对象的节点");
        Arrays.fill(packet, (byte) 0);
        check(codec.objectCodec().decode(((ByteValue) bytes).value(), codec).get("name").orElseThrow().toJava(String.class).equals("first"),
                "容器快照与交付的网络字节没有隔离");
        of(frame).toLua();
        var lua = parent.get("child").orElseThrow().current();
        triangle(java, bytes, lua);
        child.put(Map.of("name", "second"));
        var latest = codec.objectCodec().decode(codec.objectCodec().encode(parent, codec), codec).get("child").orElseThrow().toJava(DataObject.class);
        check(latest.get("name").orElseThrow().toJava(String.class).equals("second") && latest.get("ignored").isEmpty()
                && bytes == parent.get("child").orElseThrow().current(), "组合容器时数据过期或新增了重复节点");
        of(frame).toLua();
        check(parent.get("child").orElseThrow().current() == lua, "重复生成了 Lua 容器节点");
        triangle(java, bytes, lua);
    }

    private static void replace(DataCodecRegistry codec) {
        byte[] original = {1, 2};
        var java = new JavaValue<>(original);
        var data = new DataObject(Map.of("k", java, "shared", java));
        of(java).toBytes()[0] = 99;
        var bytes = data.get("k").orElseThrow().current();
        check(bytes == data.get("shared").orElseThrow().current() && ((ByteValue) bytes).value()[0] == 1, "字节缓存被写穿");
        of(bytes).toLua();
        var lua = data.get("k").orElseThrow().current();
        triangle(java, bytes, lua);
        original[0] = 3;
        data.put("k", java);
        var fresh = data.get("k").orElseThrow().current();
        check(fresh != java && fresh.forward() == fresh && fresh.backward() == fresh, "再次写入同一引用未换环");
        check(of(fresh).toBytes()[0] == 3 && of(bytes).toBytes()[0] == 1, "跨环复用了旧字节");
        check(data.get("k").orElseThrow().toJava(byte[].class) == original, "转换丢失 Java 原始引用");
        triangle(java, bytes, lua);
    }

    private static void errors(DataCodecRegistry codec) {
        var unregistered = new JavaValue<>(new Object());
        var data = new DataObject(Map.of("k", unregistered));
        var field = data.get("k").orElseThrow();
        check(field.toBytes() == null && field.toLua() == null, "未登记的原始引用应返回 null");
        check(field.current() == unregistered && unregistered.forward() == unregistered && unregistered.backward() == unregistered
                && codec.objectCodec().decode(codec.objectCodec().encode(data, codec), codec).values().isEmpty(), "未登记的引用被发布");
        var number = new JavaValue<>(Long.MAX_VALUE);
        data.put("k", number);
        reject(() -> of(number).toLua());
        check(data.get("k").orElseThrow().current() == number && number.forward() == number, "失败的转换发布了中转节点");
        var bytes = fromJava(codec, 42);
        data.put("k", bytes);
        reject(() -> of(bytes).toJava(String.class));
        check(bytes.backward() == bytes && data.get("k").orElseThrow().current() == bytes, "错误目标类型污染了环");
    }

    private static void concurrent(DataCodecRegistry codec) {
        var java = new JavaValue<>("hello");
        var data = new DataObject(Map.of("k", java));
        IntStream.range(0, 512).parallel().forEach(i -> {
            switch (i % 3) {
                case 0 -> check(of(java).toJava(String.class).equals("hello"), "并发 Java 转换错误");
                case 1 -> check(of(java).toBytes().length == 5, "并发字节转换错误");
                case 2 -> check(of(java).toLua().toString().equals("hello"), "并发 Lua 转换错误");
            }
        });
        triangle(java, java.forward(), java.backward());
        check(java.forward() instanceof ByteValue && java.backward() instanceof LuaValue
                || java.forward() instanceof LuaValue && java.backward() instanceof ByteValue,
                "并发转换丢失表示或插入同一种表示两次");
        check(convert(codec, data, 0) == java, "并发转换替换原始节点");
    }

    private static void reject(Runnable call) {
        try { call.run(); }
        catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("错误转换应失败");
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
