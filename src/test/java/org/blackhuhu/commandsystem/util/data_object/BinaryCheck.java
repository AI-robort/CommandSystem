package org.blackhuhu.commandsystem.util.data_object;

import com.google.gson.JsonArray;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import net.minecraft.nbt.NbtOps;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec.Limits;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.util.data_object.codec.DataCodecRegistry;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** 二进制协议、结构化存档及跨容器共享限额。 */
public final class BinaryCheck {
    private BinaryCheck() {}

    public static void run(DataObjectCodec codec) {
        var registry = codec.registry();
        DataType unknown = new DataType("extension:mesh", 13);
        var mesh = registry.fromBytes(unknown, new byte[]{0, 42, -1});
        DataObject test = codec.builder()
                .put("名称", "仓库🌍").put("id", Long.MAX_VALUE)
                .put("nested", Map.of("mesh", mesh))
                .put("list", Arrays.asList(List.of(1L), true, null))
                .putNull("empty").build();
        byte[] encoded = codec.encode(test);
        DataObject copy = codec.decode(encoded);
        Arrays.fill(encoded, (byte) 0);
        check(Arrays.equals(codec.encode(test), codec.encode(copy)), "字节往返和输入隔离");
        check(copy.getString("名称").equals("仓库🌍") && copy.getLong("id") == Long.MAX_VALUE, "UTF-8 和长整数");
        check(copy.revision().equals(test.revision()) && copy.getObject("nested").revision()
                .equals(test.getObject("nested").revision()), "根对象和嵌套对象的修订标识");
        var retained = copy.getDataValue("nested.mesh");
        check(retained.type().equals(unknown) && Arrays.equals(retained.bytes(), mesh.bytes()), "未知类型原样保留");
        check(copy.getList("list").getLast().isNull() && copy.get("empty").orElseThrow().isNull(), "显式空值");
        structured(codec, test, JsonOps.INSTANCE);
        structured(codec, test, NbtOps.INSTANCE);
        var localOnly = codec.builder().putLocal("runtime", new Object()).build();
        var mixed = test.with("refs", List.of(localOnly)).withLocal("hidden", new byte[]{9});
        structured(codec, mixed, JsonOps.INSTANCE);
        structured(codec, mixed, NbtOps.INSTANCE);
        var projected = codec.decode(codec.encode(mixed));
        check(projected.get("hidden").isEmpty() && projected.getList("refs").size() == 1
                && registry.toJava(projected.getList("refs").getFirst(), DataObject.class).values().isEmpty(),
                "列表中的纯本地对象应保留下标并写成空对象");
        if (codec.limits().valueBytes() >= 70_000 && codec.limits().objectBytes() >= 71_000) {
            structured(codec, codec.fromMap(Map.of("large", new byte[70_000])), NbtOps.INSTANCE);
        }
        JsonArray invalid = new JsonArray();
        invalid.add("?bad");
        check(codec.structured().parse(JsonOps.INSTANCE, invalid).error().isPresent(), "结构化错误通过 DataResult 返回");

        byte[] one = codec.encode(codec.builder().putNull("a").build());
        for (int length = 0; length < one.length; length++) {
            byte[] truncated = Arrays.copyOf(one, length);
            reject(() -> codec.decode(truncated));
        }
        reject(() -> codec.decode(Arrays.copyOf(one, one.length + 1)));
        reject(() -> codec.decode(changeInt(one, 0, codec.formatVersion() + 1)));
        reject(() -> codec.decode(changeInt(one, 20, Integer.MAX_VALUE)));
        reject(() -> codec.decode(changeInt(one, 24, -1)));
        reject(() -> codec.decode(changeInt(one, one.length - 4, Integer.MAX_VALUE)));
        reject(() -> codec.decode(changeInt(one, one.length - 8, 0)));
        byte[] badKey = one.clone();
        badKey[28] = (byte) 0xff;
        reject(() -> codec.decode(badKey));
        byte[] duplicate = codec.encode(codec.builder().putNull("a").putNull("b").build());
        duplicate[one.length + 4] = 'a';
        reject(() -> codec.decode(duplicate));

        // 根字段、一个列表项、两个嵌套字段共四项，根对象和两级子容器共三层。
        DataObject nested = codec.fromMap(Map.of("k", List.of(Map.of("x", 1, "y", 2))));
        byte[] nestedBytes = codec.encode(nested);
        restricted(new Limits(4096, 2, 1, 2048, 3, 4)).decode(nestedBytes);
        for (Limits limits : List.of(new Limits(4096, 2, 1, 2048, 3, 3),
                new Limits(4096, 2, 1, 2048, 2, 4), new Limits(4096, 1, 1, 2048, 3, 4),
                new Limits(4096, 2, 1, 20, 3, 4), new Limits(nestedBytes.length - 1, 2, 1, 2048, 3, 4))) {
            DataObjectCodec small = restricted(limits);
            reject(() -> small.decode(nestedBytes));
            reject(() -> small.encode(nested));
        }
        embeddedLimits();
        nestedExactClass();
    }

    private static void embeddedLimits() {
        var small = restricted(new Limits(4096, 2, 4, 2048, 4, 2));
        var registry = small.registry();
        DataObject pair = small.builder().putNull("x").putNull("y").build();
        var wrapped = registry.fromJava(pair);
        var wrappedList = registry.fromJava(Arrays.asList(null, null));
        reject(() -> registry.fromJava(List.of(pair)));
        reject(() -> registry.fromJava(List.of(wrapped)));
        reject(() -> registry.fromJava(Map.of("k", wrappedList)));
        registry.fromJava(List.of(pair.without("x")));

        var shallow = restricted(new Limits(4096, 4, 4, 2048, 2, 10));
        var nested = shallow.fromMap(Map.of("x", List.of()));
        reject(() -> shallow.registry().fromJava(List.of(nested)));
        var existing = shallow.registry().fromJava(List.of(List.of()));
        reject(() -> shallow.registry().fromJava(Map.of("k", existing)));
    }

    private static final class TypedList extends ArrayList<String> {
        private static final long serialVersionUID = 1L;
    }

    private static void nestedExactClass() {
        var registry = new DataCodecRegistry();
        var type = new DataType("example:typed_list", 1);
        registry.registerJava(type, new JavaDataCodec<TypedList>() {
            @Override public Class<TypedList> javaType() { return TypedList.class; }
            @Override public byte[] encodeJava(TypedList value) { return new byte[0]; }
            @Override public TypedList decodeJava(byte[] bytes) { return new TypedList(); }
        });
        registry.freeze();
        var list = new TypedList();
        var nested = registry.object(registry.fromJava(Map.of("k", list)));
        check(nested.getDataValue("k").type().equals(registry.fromJava(list).type()),
                "嵌套容器应优先使用与顶层相同的精确类型映射");
    }

    private static DataObjectCodec restricted(Limits limits) {
        var registry = new DataCodecRegistry();
        var codec = new org.blackhuhu.commandsystem.util.data_object.codec.DataObjectCodec(registry, limits);
        registry.freeze();
        return codec;
    }

    private static byte[] changeInt(byte[] bytes, int at, int value) {
        return ByteBuffer.wrap(bytes.clone()).putInt(at, value).array();
    }

    private static <T> void structured(DataObjectCodec codec, DataObject object, DynamicOps<T> ops) {
        T tag = codec.structured().encodeStart(ops, object).getOrThrow();
        DataObject result = codec.structured().parse(ops, tag).getOrThrow();
        check(Arrays.equals(codec.encode(object), codec.encode(result)), "结构化存档往返");
        check(!DataObjectContents.hasLocal(result), "结构化存档泄漏本地字段");
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void reject(Runnable action) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("应拒绝不合规的数据");
    }
}
