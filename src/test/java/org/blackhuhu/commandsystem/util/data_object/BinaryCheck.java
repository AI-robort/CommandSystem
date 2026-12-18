package org.blackhuhu.commandsystem.util.data_object;

import com.google.gson.JsonArray;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import net.minecraft.nbt.NbtOps;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.ByteValue;
import org.blackhuhu.commandsystem.api.data.Value;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec.Limits;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.util.data_object.codec.DataCodecRegistry;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 二进制协议、结构化存档及跨容器共享限额。 */
public final class BinaryCheck {
    private BinaryCheck() {}

    public static void run(DataObjectCodec codec) {
        DataType unknown = new DataType("extension:mesh", 13);
        var mesh = codec.fromBytes(unknown, new byte[]{0, 42, -1});
        var fields = new LinkedHashMap<String, Object>();
        fields.put("名称", "仓库🌍");
        fields.put("id", Long.MAX_VALUE);
        fields.put("nested", Map.of("mesh", mesh));
        fields.put("list", Arrays.asList(List.of(1L), true, null));
        fields.put("empty", null);
        DataObject test = codec.fromMap(fields);
        byte[] encoded = codec.encode(test);
        // 旧格式 1 的对象头中包含非零修订号。读取后应保留内容，重新编码时清空兼容字段。
        Arrays.fill(encoded, 4, 20, (byte) 0x5a);
        DataObject copy = codec.decode(encoded);
        Arrays.fill(encoded, (byte) 0);
        check(Arrays.equals(codec.encode(test), codec.encode(copy)), "旧格式往返和输入隔离");
        check(copy.get("名称", codec, String.class).equals("仓库🌍") && copy.get("id", codec, Long.class) == Long.MAX_VALUE,
                "UTF-8 和长整数");
        check(List.copyOf(copy.values().keySet()).equals(List.copyOf(fields.keySet())), "原始字段顺序");
        var retained = copy.get("nested", codec, DataObject.class).get("mesh").orElseThrow();
        check(retained instanceof ByteValue data && data.type().equals(unknown)
                && Arrays.equals(codec.toBytes(retained), codec.toBytes(mesh)), "未知类型原样保留");
        reject(() -> codec.toJava(retained, Object.class));
        check(((Value) copy.get("list", codec, List.class).getLast()).isNull()
                && copy.get("empty").orElseThrow().isNull(), "显式空值");
        structured(codec, test, JsonOps.INSTANCE);
        structured(codec, test, NbtOps.INSTANCE);
        var localOnly = new org.blackhuhu.commandsystem.util.data_object.DataObject().withLocal("runtime", new Object());
        var mixed = test.with("refs", codec.fromJava(List.of(localOnly))).withLocal("hidden", new Object()).withLocal("binary", new byte[]{9});
        structured(codec, mixed, JsonOps.INSTANCE);
        structured(codec, mixed, NbtOps.INSTANCE);
        var projected = codec.decode(codec.encode(mixed));
        check(projected.get("binary", codec, byte[].class)[0] == 9 && projected.get("hidden").isEmpty() && projected.get("refs", codec, List.class).size() == 1
                && codec.toJava((Value) projected.get("refs", codec, List.class).getFirst(), DataObject.class).values().isEmpty(),
                "列表中的纯本地对象应保留下标并写成空对象");
        if (codec.limits().valueBytes() >= 70_000 && codec.limits().objectBytes() >= 71_000) {
            structured(codec, codec.fromMap(Map.of("large", new byte[70_000])), NbtOps.INSTANCE);
        }
        JsonArray invalid = new JsonArray();
        invalid.add("?bad");
        check(codec.structured().parse(JsonOps.INSTANCE, invalid).error().isPresent(), "结构化错误通过 DataResult 返回");

        byte[] one = codec.encode(codec.fromMap(Map.of("a", codec.fromJava(null))));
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
        byte[] duplicate = codec.encode(codec.fromMap(Map.of("a", codec.fromJava(null), "b", codec.fromJava(null))));
        duplicate[one.length + 4] = duplicate[28];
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
        DataObject pair = small.fromMap(Map.of("x", small.fromJava(null), "y", small.fromJava(null)));
        var wrapped = small.fromJava(pair);
        var wrappedList = small.fromJava(Arrays.asList(null, null));
        reject(() -> small.fromJava(List.of(pair)));
        reject(() -> small.fromJava(List.of(wrapped)));
        reject(() -> small.fromJava(Map.of("k", wrappedList)));
        small.fromJava(List.of(pair.without("x")));

        var shallow = restricted(new Limits(4096, 4, 4, 2048, 2, 10));
        var nested = shallow.fromMap(Map.of("x", List.of()));
        reject(() -> shallow.fromJava(List.of(nested)));
        var existing = shallow.fromJava(List.of(List.of()));
        reject(() -> shallow.fromJava(Map.of("k", existing)));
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
        var codec = new org.blackhuhu.commandsystem.util.data_object.codec.DataObjectCodec(registry,
                org.blackhuhu.commandsystem.util.data_object.codec.DataObjectCodec.DEFAULT_LIMITS);
        var nested = codec.fromMap(Map.of("k", list));
        check(nested.get("k").orElseThrow() instanceof ByteValue field && field.type().equals(type)
                && field.type().equals(codec.fromJava(list).type()),
                "嵌套容器应优先使用与顶层相同的精确类型映射");
    }

    private static DataObjectCodec restricted(Limits limits) {
        var registry = new DataCodecRegistry();
        registry.freeze();
        return new org.blackhuhu.commandsystem.util.data_object.codec.DataObjectCodec(registry, limits);
    }

    private static byte[] changeInt(byte[] bytes, int at, int value) {
        return ByteBuffer.wrap(bytes.clone()).putInt(at, value).array();
    }

    private static <T> void structured(DataObjectCodec codec, DataObject object, DynamicOps<T> ops) {
        T tag = codec.structured().encodeStart(ops, object).getOrThrow();
        DataObject result = codec.structured().parse(ops, tag).getOrThrow();
        check(Arrays.equals(codec.encode(object), codec.encode(result)), "结构化存档往返");
        check(result.get("hidden").isEmpty(), "结构化存档泄漏本地字段");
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
