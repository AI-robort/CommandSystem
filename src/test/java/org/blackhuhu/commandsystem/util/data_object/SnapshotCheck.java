package org.blackhuhu.commandsystem.util.data_object;

import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.auto_register.data_object_type_register.BuiltinCodecs;
import org.blackhuhu.commandsystem.util.data_object.codec.DataCodecRegistry;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

/** 对外只使用 DataObject 契约，覆盖路径、可变输入隔离和跨端增量。 */
public final class SnapshotCheck {
    private SnapshotCheck() {}

    public static void run(DataObjectCodec codec) {
        fields(codec);
        batches(codec);
        deltas(codec);
        deltaMetadata(codec.limits());
    }

    private static void fields(DataObjectCodec codec) {
        byte[] input = {1, 2, 3};
        List<Object> items = new ArrayList<>(List.of(4, "wood"));
        items.add(null);
        var builder = codec.builder().put("position.x", 5).put("position.z", 7)
                .put("a\\.b.0", "literal").put("a\\\\b", true).putNull("owner")
                .put("list", items).put("bytes", input).put("scale", 1.25f)
                .put("wide", Long.MAX_VALUE).put("count", DataTypes.LONG, 13L);
        input[0] = 9;
        items.clear();
        DataObject first = builder.build();
        check(first.getInt("position.x") == 5 && first.getLong("position.z") == 7, "共用路径");
        check(first.getString("a\\.b.0").equals("literal") && first.getBoolean("a\\\\b"), "转义和数字键");
        check(first.get("owner").orElseThrow().isNull() && first.get("absent.a").isEmpty(), "显式空值和缺失");
        check(first.getList("list").size() == 3 && first.getList("list").getLast().isNull(), "隔离列表");
        byte[] copy = first.get("bytes", byte[].class);
        check(copy[0] == 1, "隔离输入数组");
        copy[0] = 8;
        check(first.get("bytes", byte[].class)[0] == 1, "隔离返回数组");
        check(first.getDouble("scale") == 1.25 && first.getInt("count") == 13, "数值字段");
        expect(ArithmeticException.class, () -> first.getInt("wide"));
        expect(NoSuchElementException.class, () -> first.getLong("missing"));
        expect(UnsupportedOperationException.class, () -> first.values().clear());
        expect(UnsupportedOperationException.class, () -> first.getList("list").clear());
        invalid(() -> first.getInt("scale"));
        invalid(() -> first.getString("owner"));
        invalid(() -> first.get("list.0"));
        invalid(() -> first.with("owner.child", true));
        invalid(() -> first.without("position.x.y"));
        for (String malformed : List.of("", "a.", ".a", "a..b", "a\\", "a\\q")) {
            invalid(() -> first.get(malformed));
            invalid(() -> first.with(malformed, 1));
            invalid(() -> first.without(malformed));
        }
        DataObject next = builder.set("position.x", 9).build();
        check(first.getInt("position.x") == 5 && next.getInt("position.x") == 9, "快照独立");
        check(first.values().get("list") == next.values().get("list")
                && first.get("position.z").orElseThrow() == next.get("position.z").orElseThrow(), "共享兄弟值");
        check(!next.revision().equals(first.revision()) && next.toBuilder().build().revision().equals(next.revision()),
                "修订标识");
        check(next.without("absent.key") == next && next.with("position.x", 9) == next, "无变化时复用快照");
        check(next.without("position.x").without("position.z").getObject("position").values().isEmpty(), "保留空父对象");
        DataObject merged = next.merge(codec.builder().put("position.y", 1).putNull("scale").build());
        check(merged.get("position.x").isEmpty() && merged.get("scale").orElseThrow().isNull(), "浅合并");
    }

    private static void batches(DataObjectCodec codec) {
        var map = new LinkedHashMap<String, Object>();
        map.put("place.x", 7);
        map.put("place.y", null);
        map.put("place.tags", Map.of("a.b", "raw"));
        DataObject flat = codec.fromMap(map);
        DataObject tree = codec.fromPaths(map);
        check(flat.getInt("place\\.x") == 7 && flat.get("place.y").isEmpty(), "Map 原始键");
        check(tree.getInt("place.x") == 7 && tree.get("place.y").orElseThrow().isNull()
                && tree.getString("place.tags.a\\.b").equals("raw"), "批量路径");
        DataObject.Builder builder = tree.toBuilder();
        invalid(() -> builder.put("place.x", 8));
        invalid(() -> builder.put("invalid", (Object) null));
        invalid(() -> builder.put("invalid", null));
        map.clear();
        map.put("fresh", 5);
        map.put("place", true);
        invalid(() -> builder.putAll(map));
        map.clear();
        map.put("a", Map.of("sibling", 1));
        map.put("a.b", 1);
        invalid(() -> builder.putPaths(map));
        invalid(() -> builder.putPaths(map.reversed()));
        check(builder.build() == tree, "批量失败时回滚");
        var cyclic = new ArrayList<>();
        cyclic.add(cyclic);
        invalid(() -> builder.put("cycle", cyclic));
        invalid(() -> builder.put("map", Map.of(1, "bad")));
        check(builder.build() == tree, "拒绝循环引用和非字符串键");
    }

    private static void deltas(DataObjectCodec codec) {
        DataObject before = codec.builder().put("set", 1).put("remove", "stay")
                .put("a\\.b", 2).put("old", 9).build();
        DataObject after = before.toBuilder().remove("old").remove("a\\.b")
                .putNull("a\\.b").set("set", 3).put("new", 1).build();
        DataObject delta = before.diff(after);
        check(delta.get("order").isEmpty(), "普通更新无需顺序表");
        DataObject restored = before.apply(codec.decode(codec.encode(delta)));
        check(Arrays.equals(codec.encode(after), codec.encode(restored)), "增量网络往返");
        check(restored.values().get("remove") == before.values().get("remove"), "增量复用未改动的字段");
        DataObject reordered = after.toBuilder().remove("set").put("set", 3).build();
        DataObject sort = after.diff(reordered);
        check(sort.getObject("set").values().isEmpty() && sort.getList("order").size() == 4, "仅重排");
        check(Arrays.equals(codec.encode(after.apply(sort)), codec.encode(reordered)), "还原顺序和目标修订");
        check(before.apply(before.diff(before)) == before, "空增量");
        expect(IllegalStateException.class, () -> after.apply(delta));
        invalid(() -> before.apply(delta.without("set")));
        invalid(() -> before.apply(delta.with("extra", 1)));
        invalid(() -> before.apply(delta.with("baseRevision", "0-0-0-0-0")));
        invalid(() -> before.apply(delta.with("targetRevision", before.revision().toString())));
        invalid(() -> before.apply(delta.with("remove", List.of("old", "old"))));
        invalid(() -> before.apply(delta.with("remove", List.of("absent"))));
        invalid(() -> before.apply(delta.with("remove", List.of("set"))));
        invalid(() -> after.apply(sort.with("order", List.of("remove", "remove", "new", "set"))));
        check(before.getInt("old") == 9 && before.getInt("set") == 1, "拒绝增量时原快照不变");
    }

    private static void deltaMetadata(DataObjectCodec.Limits limits) {
        var registry = new DataCodecRegistry();
        DataObjectCodec codec = new org.blackhuhu.commandsystem.util.data_object.codec.DataObjectCodec(registry, limits);
        DataType customText = new DataType("test:custom_text", 1);
        registry.registerJava(DataTypes.STRING, new BuiltinCodecs.Text());
        registry.registerJava(customText, new BuiltinCodecs.Text());
        registry.setJavaDefault(customText);
        registry.registerJava(new DataType("test:array", 1), unexpected(ArrayList.class));
        registry.registerJava(new DataType("test:object", 1), unexpected(org.blackhuhu.commandsystem.util.data_object.DataObject.class));
        registry.freeze();

        DataObject base = codec.builder().put("old", "old").put("a", "one").put("b", "two").build();
        DataObject target = codec.builder().put("b", "two").put("a", "updated").build();
        DataObject delta = codec.decode(codec.encode(base.diff(target)));
        check(delta.getDataValue("baseRevision").type().equals(DataTypes.STRING)
                && delta.getDataValue("targetRevision").type().equals(DataTypes.STRING)
                && delta.getList("remove").getFirst().type().equals(DataTypes.STRING)
                && delta.getList("order").stream().allMatch(v -> v.type().equals(DataTypes.STRING)),
                "增量元数据类型固定");
        check(delta.getDataValue("set.a").type().equals(customText)
                && Arrays.equals(codec.encode(base.apply(delta)), codec.encode(target)), "保留业务默认类型");
        invalid(() -> base.apply(delta.with("baseRevision", customText, base.revision().toString())));
        invalid(() -> base.apply(delta.with("targetRevision", customText, target.revision().toString())));
        invalid(() -> base.apply(delta.with("remove", DataTypes.LIST, List.of("old"))));
        invalid(() -> base.apply(delta.with("order", DataTypes.LIST, List.of("b", "a"))));
        invalid(() -> base.apply(delta.with("set", customText, "invalid")));
        invalid(() -> base.apply(delta.with("remove", customText, "invalid")));
    }

    private static <T> JavaDataCodec<T> unexpected(Class<T> type) {
        return new JavaDataCodec<>() {
            @Override public Class<T> javaType() { return type; }
            @Override public byte[] encodeJava(T value) { throw new AssertionError("增量元数据不应自动推断 " + type); }
            @Override public T decodeJava(byte[] bytes) { throw new AssertionError("不应解码业务容器 " + type); }
        };
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }

    private static void invalid(Runnable action) {
        expect(IllegalArgumentException.class, action);
    }

    private static void expect(Class<? extends RuntimeException> expected, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ex) {
            if (expected.isInstance(ex)) return;
            throw ex;
        }
        throw new AssertionError("预期抛出 " + expected.getSimpleName());
    }
}
