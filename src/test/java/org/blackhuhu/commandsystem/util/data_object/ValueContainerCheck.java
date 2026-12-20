package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.data.ByteValue;
import org.blackhuhu.commandsystem.api.data.JavaValue;
import org.blackhuhu.commandsystem.api.data.LuaValue;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.squiddev.cobalt.LuaTable;
import org.squiddev.cobalt.ValueFactory;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromJava;
import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromLua;
import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromMap;
import static org.blackhuhu.commandsystem.util.data_object.ValueContainer.of;

/** 通过业务容器检查同端、二进制和 Lua 三条访问路径。 */
public final class ValueContainerCheck {
    private ValueContainerCheck() {}

    public static void run(DataCodecRegistry codec) throws Exception {
        automatic(codec);
        fields(codec);
        lists(codec);
        copies(codec);
        System.out.println("ValueContainerCheck OK");
    }

    private static void automatic(DataCodecRegistry codec) {
        var data = new DataObject();
        var reference = new StringBuilder("local");
        data.put("ref", reference);
        data.put("n", 8);
        data.put("title", "drone");
        check(data.get("ref").orElseThrow().toJava(StringBuilder.class) == reference
                && data.get("n").orElseThrow().toJava(Integer.class) == 8, "写入或直接读取改动了原始 Java 类型");
        var field = data.get("title").orElseThrow();
        var java = field.current();
        check(java instanceof JavaValue<?> && java.forward() == java, "写入提前生成其他表示");
        check(field.toJava(String.class).equals("drone") && field.current() == java && java.forward() == java,
                "同类型读取不应生成字节");
        check(field.toLua().toString().equals("drone"), "共享注册表未解析 Lua");
        var lua = field.current();
        check(lua instanceof LuaValue && lua.forward() == java && lua.backward() == java,
                "Lua 转换提前发布了字节节点");
        check(new String(field.toBytes(), StandardCharsets.UTF_8).equals("drone"), "共享注册表未解析字节");
        var bytes = field.current();
        check(field.toJava(String.class).equals("drone") && field.current() == java, "重复读取没有回到原节点");
        field.toLua();
        check(field.current() == lua, "共享注册表丢失 Lua 缓存");
        field.toBytes();
        check(field.current() == bytes, "共享注册表没有复用字节节点");

        var imported = fromMap(codec, Map.of("count", 8, "child", Map.of("name", "test")));
        var count = imported.get("count").orElseThrow();
        check(count.current() instanceof JavaValue<?> && count.toJava(Long.class) == 8L,
                "显式导入应保留协议整数规则并延迟编码");
        var decoded = codec.objectCodec().decode(codec.objectCodec().encode(imported, codec), codec);
        check(decoded.get("count").orElseThrow().toJava(Long.class) == 8L, "无参查询未从字节恢复 Java 数据");
        var child = decoded.get("child").orElseThrow().toJava(DataObject.class);
        check(child.get("name").orElseThrow().toLua().toString().equals("test"), "嵌套字节转换 Lua 失败");
        var fresh = fromMap(codec, Map.of("count", 8, "child", Map.of("name", "test")));
        var current = fresh.get("count").orElseThrow().current();
        check(fresh.equals(decoded) && decoded.equals(fresh) && fresh.hashCode() == decoded.hashCode(),
                "不同原始表示的值或哈希不一致");
        check(fresh.get("count").orElseThrow().current() == current && current.forward() == current,
                "比较不应切换入口或挂接节点");
        check(!fresh.equals(decoded.with("count", fromJava(codec, 9))), "不同值不能相等");
    }

    private static void fields(DataCodecRegistry codec) {
        var node = new org.blackhuhu.commandsystem.util.data_object.value.JavaValue<>("first");
        var field = new org.blackhuhu.commandsystem.util.data_object.ValueContainer(node);
        var data = new DataObject(Map.of("name", field));
        Map<String, ValueContainer> fields = data.values();
        var shallow = new DataObject(fields);
        check(fields.get("name") == field && shallow.get("name").orElseThrow() == field, "浅复制应共享容器");
        check(field.toLua().toString().equals("first") && field.current() instanceof LuaValue, "Lua 入口");
        var lua = field.current();
        byte[] bytes = field.toBytes();
        check(field.current() instanceof ByteValue && new String(bytes, StandardCharsets.UTF_8).equals("first"), "字节入口");
        check(data.get("name").orElseThrow().toJava(String.class).equals("first") && field.current() == node, "三参数读取未委托给容器");
        check(data.get("name").orElseThrow() == field && data.values().get("name") == field, "转换替换了容器");
        of(node).toLua();
        check(field.current() == lua, "旧节点入口没有共享容器的环");

        var detached = DataObject.copyOf(data);
        check(detached.get("name").orElseThrow() != field && detached.equals(data), "复制容器连带复制了环");
        data.put(fields);
        var replacement = data.get("name").orElseThrow();
        check(replacement != field && replacement.current().forward() == replacement.current(), "批量覆写未脱离旧环");
        data.put(Map.of("name", "second"));
        check(field.toJava(String.class).equals("first") && data.get("name").orElseThrow().toJava(String.class).equals("second")
                && shallow.get("name").orElseThrow() == field, "旧容器写穿新数据");
        var raw = new Object();
        var local = data.withLocal("ref", raw).get("ref").orElseThrow();
        check(local.toJava(Object.class) == raw, "原始引用丢失");
    }

    private static void lists(DataCodecRegistry codec) throws Exception {
        var fromJava = fromMap(codec, Map.of("items", List.of("abc", Map.of("n", 7), List.of(true))));
        for (var data : List.of(fromJava, codec.objectCodec().decode(codec.objectCodec().encode(fromJava, codec), codec), DataObject.copyOf(fromJava))) {
            ValueContainer items = data.get("items").orElseThrow();
            List<?> list = items.toJava(List.class);
            ValueContainer text = (ValueContainer) list.get(0);
            check(text.toLua().toString().equals("abc") && text.current() instanceof LuaValue,
                    "Java 或二进制列表没有使用字段容器");
            check(((ValueContainer) list.get(1)).toJava(DataObject.class).get("n").orElseThrow().toJava(Long.class) == 7L,
                    "列表下的对象丢失");
            var inner = ((ValueContainer) list.get(2)).toJava(List.class);
            check(((ValueContainer) inner.getFirst()).toJava(Boolean.class), "嵌套列表未统一为容器");
            items.toBytes();
            check(items.toJava(List.class).getFirst() == text, "列表往返换掉了元素容器");
            try {
                list.clear();
                throw new AssertionError("协议列表允许修改");
            } catch (UnsupportedOperationException expected) {}
        }

        LuaTable table = new LuaTable();
        table.rawset(1, ValueFactory.valueOf("lua"));
        var source = fromLua(codec, DataTypes.LIST, table);
        var data = new DataObject(Map.of("items", source));
        var list = data.get("items").orElseThrow().toJava(List.class);
        var element = (ValueContainer) list.getFirst();
        check(element.current() instanceof LuaValue && element.toJava(String.class).equals("lua"),
                "Lua 列表没有保留原始表示");
        var restored = codec.objectCodec().decode(codec.objectCodec().encode(data, codec), codec).get("items").orElseThrow().toJava(List.class);
        check(((ValueContainer) restored.getFirst()).toJava(String.class).equals("lua"), "Lua 列表二进制往返");
    }

    private static void copies(DataCodecRegistry codec) {
        var data = fromMap(codec, Map.of("bytes", new byte[]{1}));
        var field = data.get("bytes").orElseThrow();
        field.toJava(byte[].class)[0] = 4;
        var java = (JavaValue<?>) field.current();
        ((byte[]) java.value())[0] = 5;
        check(field.toJava(byte[].class)[0] == 1 && field.current() == java, "业务副本破坏缓存或重复创建节点");
        field.toBytes()[0] = 9;
        check(field.toBytes()[0] == 1, "交付的字节写穿容器");
    }

    private static void check(boolean passed, String message) {
        if (!passed) throw new AssertionError(message);
    }
}
