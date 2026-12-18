package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

/** 构建和取字段不依赖编解码器。显式传入的编解码器只用于本次读取。 */
public final class SnapshotCheck {
    private SnapshotCheck() {}

    public static void run(DataObjectCodec codec) {
        writes(codec);
        nestedWrites(codec, false);
        nestedWrites(codec, true);
        nestedBatch(codec);
        localMap(codec);
        var empty = new DataObject();
        check(empty.values().isEmpty() && empty.get("missing").isEmpty(), "空快照");
        var x = codec.fromJava(12);
        var input = new LinkedHashMap<String, Value>();
        input.put("a.b", x);
        input.put("a\\b", codec.fromJava("text"));
        input.put("a", codec.fromJava(Map.of("b", 7)));
        input.put("nil", codec.fromJava(null));
        var data = new DataObject(input);
        input.clear();
        check(List.copyOf(data.values().keySet()).equals(List.of("a.b", "a\\b", "a", "nil")), "字段顺序或输入隔离");
        check(data.get("a.b").orElseThrow() == x && data.get("a.b", codec, Long.class) == 12L, "点号是键的一部分");
        check(data.get("a\\b", codec, String.class).equals("text"), "反斜杠是键的一部分");
        var child = data.get("a", codec, org.blackhuhu.commandsystem.api.DataObject.class);
        check(child.get("b", codec, Long.class) == 7L, "嵌套字段应分两步读取");
        check(data.get("nil").orElseThrow().isNull() && data.get("missing").isEmpty(), "显式空值和字段缺失");
        expect(NoSuchElementException.class, () -> data.get("missing", codec, Long.class));
        expect(IllegalArgumentException.class, () -> data.get("nil", codec, Long.class));
        expect(IllegalArgumentException.class, () -> data.get("a.b", codec, String.class));
        expect(UnsupportedOperationException.class, () -> data.values().clear());
        expect(IllegalArgumentException.class, () -> new DataObject(null));
        expect(IllegalArgumentException.class, () -> new DataObject(Map.of("", x)));
        expect(IllegalArgumentException.class, () -> data.with("bad", null));
        expect(IllegalArgumentException.class, () -> data.withLocal("bad", null));
        var duplicate = new IdentityHashMap<String, Value>();
        duplicate.put(new String("same"), x);
        duplicate.put(new String("same"), x);
        expect(IllegalArgumentException.class, () -> new DataObject(duplicate));

        var next = data.with("a.b", codec.fromJava(9)).without("a\\b").with("z", x);
        check(List.copyOf(next.values().keySet()).equals(List.of("a.b", "a", "nil", "z")), "替换或追加顺序");
        check(next.get("a.b", codec, Long.class) == 9L && data.get("a.b", codec, Long.class) == 12L
                && data.get("a\\b").isPresent() && empty.values().isEmpty(), "原快照被修改");
        next.get("a", codec, DataObject.class).put("b", codec.fromJava(19));
        check(child.get("b", codec, Long.class) == 7, "派生对象的嵌套写入影响了原值");
        check(next.without("missing").equals(next), "删除缺失键");

        var reference = new byte[]{1, 2};
        var local = data.withLocal("runtime", reference);
        check(local.get("runtime", codec, byte[].class) == reference, "本地引用身份");
        expect(IllegalArgumentException.class, () -> local.get("runtime", codec, Long.class));
        var field = local.get("runtime").orElseThrow();
        expect(IllegalArgumentException.class, () -> codec.toBytes(field));
        expect(IllegalArgumentException.class, () -> codec.toLua(field));
        expect(IllegalArgumentException.class, () -> codec.fromJava(List.of(field)));
        check(codec.decode(codec.encode(local)).get("runtime").isEmpty(), "本地字段泄漏");

        var bytes = codec.fromJava(reference);
        reference[0] = 8;
        byte[] copy = codec.toJava(bytes, byte[].class);
        check(copy[0] == 1, "原数组泄漏");
        copy[0] = 7;
        check(codec.toBytes(bytes)[0] == 1, "返回的数组未隔离");
        var list = new ArrayList<>();
        list.add(list);
        expect(IllegalArgumentException.class, () -> codec.fromJava(list));
        var map = new HashMap<String, Object>();
        map.put("self", map);
        expect(IllegalArgumentException.class, () -> codec.fromMap(map));
        expect(IllegalArgumentException.class, () -> codec.fromJava(Map.of(1, "bad")));
        expect(IllegalArgumentException.class, () -> codec.fromJava(new Object()));
        var cycle = new DataObject();
        var self = codec.fromJava(cycle);
        cycle.put("self", self);
        expect(IllegalArgumentException.class, () -> codec.encode(cycle));
        expect(IllegalArgumentException.class, () -> codec.toLua(self));
        expect(IllegalArgumentException.class, () -> DataObject.copyOf(cycle));
    }

    private static void writes(DataObjectCodec codec) {
        var data = new DataObject();
        var reader = data;
        var first = codec.fromJava(1);
        data.put("x", first);
        check(reader.get("x").orElseThrow() == first, "首次写入须保存传入实例");
        var stamp = first.stamp();
        var incoming = codec.fromJava(2L);
        data.put("x", incoming);
        check(reader.get("x").orElseThrow() == first && codec.toJava(first, Long.class) == 2,
                "同类型应原地替换完整内容");
        check(!stamp.same(first.stamp()) && !incoming.stamp().same(first.stamp()), "原地更新未生成独立的新戳");
        var saved = first.stamp();
        codec.encode(data);
        codec.toLua(first);
        check(saved.same(first.stamp()) && first.equals(incoming) && first.hashCode() == incoming.hashCode(),
                "读取推进了戳或戳参与了内容比较");

        var local = new LocalValue<>(new StringBuilder("before"));
        data.put("x", local);
        check(data.get("x").orElseThrow() == local && first.stamp().same(saved), "切换类别影响了旧引用");
        var ref = new StringBuilder("after");
        var before = local.stamp();
        data.put("x", new LocalValue<>(ref));
        check(data.get("x").orElseThrow() == local && local.value() == ref && !before.same(local.stamp()),
                "同类本地引用没有原地更新");
        var different = new LocalValue<>(3);
        data.put("x", different);
        check(data.get("x").orElseThrow() == different && local.value() == ref, "异类本地引用须替换");
        data.put("x", first);
        check(data.get("x").orElseThrow() == first, "本地字段转成数据字段须直接保存");
        var anotherType = codec.fromJava("text");
        data.put("x", anotherType);
        check(data.get("x").orElseThrow() == anotherType, "协议类型不同应换实例");
        var v1 = codec.fromBytes(new org.blackhuhu.commandsystem.api.data.DataType("test:item", 1), new byte[]{1});
        var v2 = codec.fromBytes(new org.blackhuhu.commandsystem.api.data.DataType("test:item", 2), new byte[]{2});
        data.put("version", v1);
        data.put("version", v2);
        check(data.get("version").orElseThrow() == v2, "协议格式版本不同应换实例");

        var list = codec.fromJava(List.of(1, 2));
        data.put("list", list);
        data.put("list", codec.fromJava(List.of(3)));
        check(codec.toJava(list, List.class).size() == 1, "列表应整体替换");

        var left = codec.fromJava(10);
        var right = codec.fromJava(20);
        var aliases = new DataObject(Map.of("alsoLeft", left));
        var pair = new DataObject();
        pair.put("left", left);
        pair.put("right", right);
        var batch = new LinkedHashMap<String, Value>();
        batch.put("right", left);
        batch.put("left", right);
        batch.put("new", local);
        pair.put(batch);
        check(pair.get("left", codec, Long.class) == 20 && pair.get("right", codec, Long.class) == 10
                && aliases.get("alsoLeft", codec, Long.class) == 20, "批量交换覆盖来源或丢失共享引用");
        check(List.copyOf(pair.values().keySet()).equals(List.of("left", "right", "new"))
                && pair.get("new").orElseThrow() == local, "批量写入顺序或实例错误");
        var untouched = left.stamp();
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
        check(untouched.same(left.stamp()) && pair.get("left", codec, Long.class) == 20,
                "无效批次写入了部分字段");
    }

    private static void nestedWrites(DataObjectCodec codec, boolean batch) {
        var root = new DataObject();
        var nested = new DataObject(Map.of("y", codec.fromJava(2), "z", codec.fromJava(3)));
        var child = new DataObject(Map.of("x", codec.fromJava(1), "nested", codec.fromJava(nested)));
        var childField = codec.fromJava(child);
        root.put("child", childField);
        var nestedField = child.get("nested").orElseThrow();
        var x = child.get("x").orElseThrow();
        var y = nested.get("y").orElseThrow();
        var z = nested.get("z").orElseThrow();
        var childStamp = childField.stamp();
        var nestedStamp = nestedField.stamp();
        var xStamp = x.stamp();
        var yStamp = y.stamp();
        var zStamp = z.stamp();
        var incomingY = codec.fromJava(20);
        var incomingStamp = incomingY.stamp();
        var update = codec.fromJava(Map.of("nested", Map.of("y", incomingY)));
        if (batch) root.put(Map.of("child", update));
        else root.put("child", update);

        check(root.get("child").orElseThrow() == childField && root.get("child", codec, DataObject.class) == child
                && child.get("nested").orElseThrow() == nestedField && child.get("nested", codec, DataObject.class) == nested,
                "递归写入丢失原来的对象或字段引用");
        check(nested.get("y").orElseThrow() == y && codec.toJava(y, Long.class) == 20L,
                "持有的 y 引用没有看到新值");
        check(!childStamp.same(childField.stamp()) && !nestedStamp.same(nestedField.stamp()) && !yStamp.same(y.stamp()),
                "显式写入的父子字段应分别更新戳");
        check(child.get("x").orElseThrow() == x && nested.get("z").orElseThrow() == z
                && codec.toJava(x, Long.class) == 1L && codec.toJava(z, Long.class) == 3L
                && xStamp.same(x.stamp()) && zStamp.same(z.stamp()), "未传入的字段或戳被改动");
        check(incomingStamp.same(incomingY.stamp()), "写入反向修改了来源");
        var restored = codec.decode(codec.encode(root)).get("child", codec, DataObject.class);
        check(restored.equals(child), "递归写入结果在传输时丢失");
        var parentStamp = nestedField.stamp();
        nested.put("y", codec.fromJava(30));
        check(parentStamp.same(nestedField.stamp()), "直接写子字段不应反向更新父字段");
        var added = codec.fromJava("new");
        var replacement = new LocalValue<>(7);
        root.put("child", codec.fromJava(Map.of("nested", Map.of("added", added, "y", replacement))));
        check(nested.get("added").orElseThrow() == added && nested.get("y").orElseThrow() == replacement
                && codec.toJava(y, Long.class) == 30L, "新增或换类型应直接安装传入实例");
        root.put("child", codec.fromJava(Map.of("nested", Map.of("y", codec.fromJava(null)))));
        check(nested.get("y").orElseThrow().isNull() && zStamp.same(z.stamp()), "显式空值不应删除兄弟键");
    }

    private static void nestedBatch(DataObjectCodec codec) {
        var a = codec.fromJava(Map.of("n", 1, "keep", true));
        var b = codec.fromJava(Map.of("n", 2));
        var root = new DataObject(Map.of("a", a, "b", b));
        root.put(Map.of("a", b, "b", a));
        var left = codec.toJava(a, DataObject.class);
        var right = codec.toJava(b, DataObject.class);
        check(left.get("n", codec, Long.class) == 2L && right.get("n", codec, Long.class) == 1L
                && left.get("keep", codec, Boolean.class) && right.get("keep", codec, Boolean.class),
                "批量交换子对象应使用写入前的内容");

        var cycle = new DataObject();
        var cyclicField = codec.fromJava(cycle);
        cycle.put("self", cyclicField);
        var invalid = new LinkedHashMap<String, Object>();
        invalid.put("a", codec.fromJava(Map.of("n", 9)));
        invalid.put("b", cyclicField);
        var stamp = a.stamp();
        expect(IllegalArgumentException.class, () -> root.put(invalid));
        check(stamp.same(a.stamp()) && left.get("n", codec, Long.class) == 2L, "循环输入留下部分修改");
    }

    private static void localMap(DataObjectCodec codec) {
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
        plain.forEach((key, value) -> check(root.get(key).orElseThrow() instanceof LocalValue<?> local
                && local.value() == value, "普通值没有按引用保存 " + key));
        check(codec.decode(codec.encode(root)).values().isEmpty(), "普通 Map 的本地字段被传输了");
        var speed = root.get("speed").orElseThrow();
        var before = speed.stamp();
        var explicit = codec.fromJava(42L);
        var local = new LocalValue<>(ref);
        root.put(Map.of("speed", 9, "data", explicit, "newRef", local));
        check(speed == root.get("speed").orElseThrow() && !before.same(speed.stamp())
                && root.get("speed", codec, Integer.class) == 9, "同类本地字段未原地更新");
        check(root.get("data").orElseThrow() == explicit && root.get("newRef").orElseThrow() == local
                && codec.decode(codec.encode(root)).values().keySet().equals(java.util.Set.of("data")),
                "混合输入改变了显式字段的类别");
        var replacement = new DataObject();
        root.put(Map.of("child", replacement, "data", 43));
        check(root.get("child", codec, DataObject.class) == replacement
                && root.get("data").orElseThrow() instanceof LocalValue<?>, "原始输入应直接成为本地引用");
        plain.put("speed", 100);
        plain.put("bad", null);
        expect(IllegalArgumentException.class, () -> root.put(plain));
        check(root.get("speed", codec, Integer.class) == 9, "普通 Map 校验失败后发生部分写入");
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
