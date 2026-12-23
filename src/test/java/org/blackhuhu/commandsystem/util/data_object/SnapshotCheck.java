package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.data.ByteValue;
import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.util.data_object.value.JavaValue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromBytes;
import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromJava;
import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromMap;
import static org.blackhuhu.commandsystem.util.data_object.ValueContainer.of;

/** 构建和取字段不依赖编解码器。显式传入的编解码器只用于本次读取。 */
public final class SnapshotCheck {
    private SnapshotCheck() {}

    public static void run(DataCodecRegistry codec) {
        writes(codec);
        nestedWrites(codec, false);
        nestedWrites(codec, true);
        nestedBatch(codec);
        localMap(codec);
        var empty = new DataObject();
        check(empty.values().isEmpty() && empty.get("missing").isEmpty(), "空快照");
        var x = fromJava(codec, 12);
        var input = new LinkedHashMap<String, Value>();
        input.put("a.b", x);
        input.put("a\\b", fromJava(codec, "text"));
        input.put("a", fromJava(codec, Map.of("b", 7)));
        input.put("nil", fromJava(codec, null));
        var data = new DataObject(input);
        input.clear();
        check(List.copyOf(data.values().keySet()).equals(List.of("a.b", "a\\b", "a", "nil")), "字段顺序或输入隔离");
        check(data.get("a.b").orElseThrow().current() == x && data.get("a.b").orElseThrow().toJava(Long.class) == 12L, "点号是键的一部分");
        check(data.get("a\\b").orElseThrow().toJava(String.class).equals("text"), "反斜杠是键的一部分");
        var child = data.get("a").orElseThrow().toJava(org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject.class);
        check(child.get("b").orElseThrow().toJava(Long.class) == 7L, "嵌套字段应分两步读取");
        check(data.get("nil").orElseThrow().current().isNull() && data.get("missing").isEmpty(), "显式空值和字段缺失");
        expect(NoSuchElementException.class, () -> data.get("missing").orElseThrow().toJava(Long.class));
        expect(IllegalArgumentException.class, () -> data.get("nil").orElseThrow().toJava(Long.class));
        expect(IllegalArgumentException.class, () -> data.get("a.b").orElseThrow().toJava(String.class));
        expect(UnsupportedOperationException.class, () -> data.values().clear());
        expect(IllegalArgumentException.class, () -> new DataObject(null));
        expect(IllegalArgumentException.class, () -> new DataObject(Map.of("", x)));
        expect(IllegalArgumentException.class, () -> data.with("bad", null));
        expect(IllegalArgumentException.class, () -> data.withLocal("bad", null));
        var duplicate = new IdentityHashMap<String, Value>();
        duplicate.put(new String("same"), x);
        duplicate.put(new String("same"), x);
        expect(IllegalArgumentException.class, () -> new DataObject(duplicate));

        var next = data.with("a.b", fromJava(codec, 9)).without("a\\b").with("z", x);
        check(List.copyOf(next.values().keySet()).equals(List.of("a.b", "a", "nil", "z")), "替换或追加顺序");
        check(next.get("a.b").orElseThrow().toJava(Long.class) == 9L && data.get("a.b").orElseThrow().toJava(Long.class) == 12L
                && data.get("a\\b").isPresent() && empty.values().isEmpty(), "原快照被修改");
        next.get("a").orElseThrow().toJava(DataObject.class).put("b", fromJava(codec, 19));
        check(child.get("b").orElseThrow().toJava(Long.class) == 7, "派生对象的嵌套写入影响了原值");
        check(next.without("missing").equals(next), "删除缺失键");

        var reference = new byte[]{1, 2};
        var local = data.withLocal("runtime", reference);
        org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject source = local;
        var duplicateData = source.copy();
        check(duplicateData != source && duplicateData.equals(source)
                && duplicateData.hashCode() == source.hashCode(), "copy 应返回等值的新对象");
        check(duplicateData.get("runtime").orElseThrow().toJava(byte[].class) == reference
                && duplicateData.get("a").orElseThrow() != source.get("a").orElseThrow(), "复制容器或本地引用错误");
        duplicateData.put("a.b", 99L);
        duplicateData.get("a").orElseThrow().toJava(DataObject.class).put("b", fromJava(codec, 86));
        check(source.get("a.b").orElseThrow().toJava(Long.class) == 12L
                && source.get("a").orElseThrow().toJava(DataObject.class)
                .get("b").orElseThrow().toJava(Long.class) == 7L, "copy 修改了原对象或嵌套字段");
        check(local.get("runtime").orElseThrow().toJava(byte[].class) == reference, "本地引用身份");
        expect(IllegalArgumentException.class, () -> local.get("runtime").orElseThrow().toJava(Long.class));
        var field = local.get("runtime").orElseThrow();
        check(field.toBytes()[0] == 1 && field.toLua().isString(), "已登记的原始字节数组应能转换");
        expect(IllegalArgumentException.class, () -> fromJava(codec, List.of(field)));
        check(codec.objectCodec().decode(codec.objectCodec().encode(local, codec), codec).get("runtime").orElseThrow().toJava(byte[].class)[0] == 1,
                "登记过的 Java 类型在网络中丢失");
        check(local.get("runtime").orElseThrow().toJava(byte[].class) == reference, "转换后丢失 Java 原始引用");

        var bytes = fromJava(codec, reference);
        reference[0] = 8;
        byte[] copy = of(bytes).toJava(byte[].class);
        check(copy[0] == 1, "原数组泄漏");
        copy[0] = 7;
        check(of(bytes).toBytes()[0] == 1, "返回的数组未隔离");
        var list = new ArrayList<>();
        list.add(list);
        expect(IllegalArgumentException.class, () -> fromJava(codec, list));
        var map = new HashMap<String, Object>();
        map.put("self", map);
        expect(IllegalArgumentException.class, () -> fromMap(codec, map));
        expect(IllegalArgumentException.class, () -> fromJava(codec, Map.of(1, "bad")));
        expect(IllegalArgumentException.class, () -> fromJava(codec, new Object()));
        var cycle = new DataObject();
        var self = fromJava(codec, cycle);
        cycle.put("self", self);
        expect(IllegalArgumentException.class, () -> codec.objectCodec().encode(cycle, codec));
        expect(IllegalArgumentException.class, () -> of(self).toLua());
        expect(IllegalArgumentException.class, () -> DataObject.copyOf(cycle));
        expect(IllegalArgumentException.class, cycle::copy);
    }

    private static void writes(DataCodecRegistry codec) {
        var data = new DataObject();
        var reader = data;
        var first = fromJava(codec, 1);
        data.put("x", first);
        check(reader.get("x").orElseThrow().current() == first, "首次写入须保存传入实例");
        of(first).toLua();
        var incoming = fromJava(codec, 2L);
        data.put("x", incoming);
        check(reader.get("x").orElseThrow().current() == incoming && of(first).toJava(Long.class) == 1
                && reader.get("x").orElseThrow().toJava(Long.class) == 2, "同类型写入没有隔离新旧值");
        var saved = DataObject.copyOf(data);
        int hash = data.hashCode();
        codec.objectCodec().encode(data, codec);
        of(incoming).toLua();
        check(saved.equals(data) && data.hashCode() == hash, "转换影响了字段的业务相等性");

        var local = new JavaValue<>(new StringBuilder("before"));
        data.put("x", local);
        check(data.get("x").orElseThrow().current() == local && of(first).toJava(Long.class) == 1, "切换类别影响了旧引用");
        var ref = new StringBuilder("after");
        data.put("x", new JavaValue<>(ref));
        check(data.get("x").orElseThrow().current() != local && local.value().toString().equals("before")
                && data.get("x").orElseThrow().toJava(StringBuilder.class) == ref, "同类 Java 引用未断链");
        var different = new JavaValue<>(3);
        data.put("x", different);
        check(data.get("x").orElseThrow().current() == different, "异类引用未替换");
        data.put("x", first);
        var written = data.get("x").orElseThrow().current();
        check(written != first && written.forward() == written && written.equals(first), "写入带缓存节点时应脱离旧链");
        var anotherType = fromJava(codec, "text");
        data.put("x", anotherType);
        check(data.get("x").orElseThrow().current() == anotherType, "协议类型不同应换实例");
        var v1 = fromBytes(codec, new org.blackhuhu.commandsystem.api.data.DataType("test:item", 1), new byte[]{1});
        var v2 = fromBytes(codec, new org.blackhuhu.commandsystem.api.data.DataType("test:item", 2), new byte[]{2});
        data.put("version", v1);
        data.put("version", v2);
        check(data.get("version").orElseThrow().current() == v2, "协议格式版本不同应换实例");

        var list = fromJava(codec, List.of(1, 2));
        data.put("list", list);
        data.put("list", fromJava(codec, List.of(3)));
        check(of(list).toJava(List.class).size() == 2 && data.get("list").orElseThrow().toJava(List.class).size() == 1,
                "列表应整体替换并保留旧值");

        var left = fromJava(codec, 10);
        var right = fromJava(codec, 20);
        var aliases = new DataObject(Map.of("alsoLeft", left));
        var pair = new DataObject();
        pair.put("left", left);
        pair.put("right", right);
        var batch = new LinkedHashMap<String, Value>();
        batch.put("right", left);
        batch.put("left", right);
        batch.put("new", local);
        pair.put(batch);
        check(pair.get("left").orElseThrow().toJava(Long.class) == 20 && pair.get("right").orElseThrow().toJava(Long.class) == 10
                && aliases.get("alsoLeft").orElseThrow().toJava(Long.class) == 10, "批量交换覆盖来源或改动其他键");
        check(List.copyOf(pair.values().keySet()).equals(List.of("left", "right", "new"))
                && pair.get("new").orElseThrow().current() == local, "批量写入顺序或实例错误");
        var untouched = pair.get("left").orElseThrow();
        batch.put("bad", null);
        expect(IllegalArgumentException.class, () -> pair.put(batch));
        expect(IllegalArgumentException.class, () -> pair.put("", first));
        expect(IllegalArgumentException.class, () -> pair.put("left", null));
        expect(IllegalArgumentException.class, () -> pair.put(null));
        var duplicate = new IdentityHashMap<String, Value>();
        duplicate.put(new String("left"), right);
        duplicate.put(new String("left"), left);
        expect(IllegalArgumentException.class, () -> pair.put(duplicate));
        pair.put(Map.of());
        check(untouched == pair.get("left").orElseThrow() && pair.get("left").orElseThrow().toJava(Long.class) == 20,
                "无效批次写入了部分字段");
    }

    private static void nestedWrites(DataCodecRegistry codec, boolean batch) {
        var root = new DataObject();
        var nested = new DataObject(Map.of("y", fromJava(codec, 2), "z", fromJava(codec, 3)));
        var child = new DataObject(Map.of("x", fromJava(codec, 1), "nested", fromJava(codec, nested)));
        root.put("child", fromJava(codec, child));
        var childField = root.get("child").orElseThrow();
        var nestedField = child.get("nested").orElseThrow();
        var x = child.get("x").orElseThrow();
        var y = nested.get("y").orElseThrow();
        childField.toBytes();
        nestedField.toLua();
        var z = nested.get("z").orElseThrow();
        var incomingY = fromJava(codec, 20);
        var update = fromJava(codec, Map.of("nested", Map.of("y", incomingY)));
        if (batch) root.put(Map.of("child", update));
        else root.put("child", update);

        check(root.get("child").orElseThrow() != childField && root.get("child").orElseThrow().toJava(DataObject.class) == child
                && child.get("nested").orElseThrow() != nestedField && child.get("nested").orElseThrow().toJava(DataObject.class) == nested,
                "递归写入应保留子对象并替换被写入的父字段");
        check(nested.get("y").orElseThrow().current() == incomingY && y.toJava(Long.class) == 2L
                && nested.get("y").orElseThrow().toJava(Long.class) == 20L, "被写入的 y 没有脱离原缓存");
        check(child.get("x").orElseThrow() == x && nested.get("z").orElseThrow() == z
                && x.toJava(Long.class) == 1L && z.toJava(Long.class) == 3L, "缺省子键被改动");
        var restored = codec.objectCodec().decode(codec.objectCodec().encode(root, codec), codec).get("child").orElseThrow().toJava(DataObject.class);
        check(restored.equals(child), "递归写入结果在传输时丢失");
        var container = root.get("child").orElseThrow();
        container.toBytes();
        container.toLua();
        nested.put("y", fromJava(codec, 30));
        var changed = codec.objectCodec().decode(container.toBytes(), codec).get("nested").orElseThrow().toJava(DataObject.class);
        check(changed.get("y").orElseThrow().toJava(Long.class) == 30L, "子对象更新后复用了旧的父级字节");
        var lua = (org.squiddev.cobalt.LuaTable) container.toLua();
        check(((org.squiddev.cobalt.LuaTable) lua.rawget("nested")).rawget("y").toInteger() == 30,
                "子对象更新后复用了旧的父级 Lua 表");
        var added = fromJava(codec, "new");
        var replacement = new JavaValue<>(7);
        root.put("child", fromJava(codec, Map.of("nested", Map.of("added", added, "y", replacement))));
        check(nested.get("added").orElseThrow().current() == added && nested.get("y").orElseThrow().current() == replacement
                && y.toJava(Long.class) == 2L, "新增或换类型应直接安装传入实例");
        var untouchedZ = nested.get("z").orElseThrow();
        root.put("child", fromJava(codec, Map.of("nested", Map.of("y", fromJava(codec, null)))));
        check(nested.get("y").orElseThrow().current().isNull() && nested.get("z").orElseThrow() == untouchedZ, "显式空值不应删除兄弟键");
    }

    private static void nestedBatch(DataCodecRegistry codec) {
        var a = fromJava(codec, Map.of("n", 1, "keep", true));
        var b = fromJava(codec, Map.of("n", 2));
        var root = new DataObject(Map.of("a", a, "b", b));
        root.put(Map.of("a", b, "b", a));
        var left = of(a).toJava(DataObject.class);
        var right = of(b).toJava(DataObject.class);
        check(left.get("n").orElseThrow().toJava(Long.class) == 2L && right.get("n").orElseThrow().toJava(Long.class) == 1L
                && left.get("keep").orElseThrow().toJava(Boolean.class) && right.get("keep").orElseThrow().toJava(Boolean.class),
                "批量交换子对象应使用写入前的内容");

        var cycle = new DataObject();
        var cyclicField = fromJava(codec, cycle);
        cycle.put("self", cyclicField);
        var invalid = new LinkedHashMap<String, Object>();
        invalid.put("a", fromJava(codec, Map.of("n", 9)));
        invalid.put("b", cyclicField);
        var unchanged = root.get("a").orElseThrow();
        expect(IllegalArgumentException.class, () -> root.put(invalid));
        check(root.get("a").orElseThrow() == unchanged && left.get("n").orElseThrow().toJava(Long.class) == 2L, "循环输入留下部分修改");
    }

    private static void localMap(DataCodecRegistry codec) {
        var root = new DataObject();
        var ref = new Object();
        var bytes = new byte[]{1};
        var map = Map.of("id", 3);
        var list = List.of(1, 2);
        var child = new DataObject();
        Map<String, Object> plain = new LinkedHashMap<>();
        plain.put("speed", 8);
        plain.put("name", "drone");
        plain.put("ref", ref);
        plain.put("bytes", bytes);
        plain.put("map", map);
        plain.put("list", list);
        plain.put("child", child);
        root.put(plain);
        plain.forEach((key, value) -> check(root.get(key).orElseThrow().current() instanceof JavaValue<?> local
                && local.value() == value, "普通值没有按引用保存 " + key));
        var remote = codec.objectCodec().decode(codec.objectCodec().encode(root, codec), codec);
        check(remote.values().keySet().equals(java.util.Set.of("name", "bytes", "child"))
                && remote.get("child").orElseThrow().toJava(DataObject.class).values().isEmpty()
                && remote.get("name").orElseThrow().toJava(String.class).equals("drone")
                && root.get("name").orElseThrow().current() instanceof ByteValue, "仅应自动写出确切登记的 Java 类型");
        var speed = root.get("speed").orElseThrow();
        var explicit = fromJava(codec, 42L);
        var local = new JavaValue<>(ref);
        root.put(Map.of("speed", 9, "data", explicit, "newRef", local));
        check(speed != root.get("speed").orElseThrow() && speed.toJava(Integer.class) == 8
                && root.get("speed").orElseThrow().toJava(Integer.class) == 9, "同类本地字段未断链");
        check(root.get("data").orElseThrow().current() == explicit && root.get("newRef").orElseThrow().current() == local
                && codec.objectCodec().decode(codec.objectCodec().encode(root, codec), codec).values().keySet().equals(java.util.Set.of("data", "name", "bytes", "child")),
                "混合输入改变了显式字段的类别");
        var replacement = new DataObject();
        root.put(Map.of("child", replacement, "data", 43));
        check(root.get("child").orElseThrow().toJava(DataObject.class) == replacement
                && root.get("data").orElseThrow().current() instanceof JavaValue<?>, "原始输入应直接成为本地引用");
        plain.put("speed", 100);
        plain.put("bad", null);
        expect(IllegalArgumentException.class, () -> root.put(plain));
        check(root.get("speed").orElseThrow().toJava(Integer.class) == 9, "普通 Map 校验失败后发生部分写入");
    }

    private static void expect(Class<? extends RuntimeException> type, Runnable action) {
        try { action.run(); }
        catch (RuntimeException error) {
            if (type.isInstance(error)) return;
            throw error;
        }
        throw new AssertionError("预期抛出 " + type.getSimpleName());
    }

    private static void check(boolean success, String message) {
        if (!success) throw new AssertionError(message);
    }
}
