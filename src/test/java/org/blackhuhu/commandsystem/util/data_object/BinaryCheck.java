package org.blackhuhu.commandsystem.util.data_object;

import com.google.gson.JsonArray;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import net.minecraft.nbt.NbtOps;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.data.ByteValue;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry.Limits;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.util.data_object.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.util.data_object.codec.StructuredDataCodec;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromBytes;
import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromJava;
import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromMap;
import static org.blackhuhu.commandsystem.util.data_object.ValueContainer.of;

/** 二进制协议、结构化存档及跨容器共享限额。 */
public final class BinaryCheck {
    private BinaryCheck() {}

    public static void run(DataCodecRegistry codec) {
        DataType unknown = new DataType("extension:mesh", 13);
        var mesh = fromBytes(codec, unknown, new byte[]{0, 42, -1});
        var fields = new LinkedHashMap<String, Object>();
        fields.put("名称", "仓库🌍");
        fields.put("id", Long.MAX_VALUE);
        fields.put("nested", Map.of("mesh", mesh));
        fields.put("list", Arrays.asList(List.of(1L), true, null));
        fields.put("empty", null);
        DataObject test = fromMap(codec, fields);
        byte[] encoded = codec.objectCodec().encode(test, codec);
        // 旧格式 1 的对象头中包含非零修订号。读取后应保留内容，重新编码时清空兼容字段。
        Arrays.fill(encoded, 4, 20, (byte) 0x5a);
        DataObject copy = codec.objectCodec().decode(encoded, codec);
        Arrays.fill(encoded, (byte) 0);
        check(Arrays.equals(codec.objectCodec().encode(test, codec), codec.objectCodec().encode(copy, codec)), "旧格式往返和输入隔离");
        check(copy.get("名称").orElseThrow().toJava(String.class).equals("仓库🌍") && copy.get("id").orElseThrow().toJava(Long.class) == Long.MAX_VALUE,
                "UTF-8 和长整数");
        check(List.copyOf(copy.values().keySet()).equals(List.copyOf(fields.keySet())), "原始字段顺序");
        var retained = copy.get("nested").orElseThrow().toJava(DataObject.class).get("mesh").orElseThrow();
        check(retained.current() instanceof ByteValue data && data.type().equals(unknown)
                && Arrays.equals(retained.toBytes(), of(mesh).toBytes()), "未知类型原样保留");
        var original = retained.current();
        check(retained.toJava(Object.class) == null && retained.toLua() == null
                && retained.current() == original && original.forward() == original, "未知类型不应生成 Java 或 Lua 节点");
        check(((ValueContainer) copy.get("list").orElseThrow().toJava(List.class).getLast()).current().isNull()
                && copy.get("empty").orElseThrow().current().isNull(), "显式空值");
        structured(codec, test, JsonOps.INSTANCE);
        structured(codec, test, NbtOps.INSTANCE);
        var localOnly = new org.blackhuhu.commandsystem.util.data_object.DataObject().withLocal("runtime", new Object());
        var mixed = test.with("refs", fromJava(codec, List.of(localOnly))).withLocal("hidden", new Object()).withLocal("binary", new byte[]{9});
        structured(codec, mixed, JsonOps.INSTANCE);
        structured(codec, mixed, NbtOps.INSTANCE);
        var projected = codec.objectCodec().decode(codec.objectCodec().encode(mixed, codec), codec);
        check(projected.get("binary").orElseThrow().toJava(byte[].class)[0] == 9 && projected.get("hidden").isEmpty() && projected.get("refs").orElseThrow().toJava(List.class).size() == 1
                && ((ValueContainer) projected.get("refs").orElseThrow().toJava(List.class).getFirst()).toJava(DataObject.class).values().isEmpty(),
                "列表中的纯本地对象应保留下标并写成空对象");
        if (codec.limits().valueBytes() >= 70_000 && codec.limits().objectBytes() >= 71_000) {
            structured(codec, fromMap(codec, Map.of("large", new byte[70_000])), NbtOps.INSTANCE);
        }
        JsonArray invalid = new JsonArray();
        invalid.add("?bad");
        check(StructuredDataCodec.create(codec).parse(JsonOps.INSTANCE, invalid).error().isPresent(), "结构化错误通过 DataResult 返回");

        byte[] one = codec.objectCodec().encode(fromMap(codec, Map.of("a", fromJava(codec, null))), codec);
        for (int length = 0; length < one.length; length++) {
            byte[] truncated = Arrays.copyOf(one, length);
            reject(() -> codec.objectCodec().decode(truncated, codec));
        }
        reject(() -> codec.objectCodec().decode(Arrays.copyOf(one, one.length + 1), codec));
        reject(() -> codec.objectCodec().decode(changeInt(one, 0, 2), codec));
        reject(() -> codec.objectCodec().decode(changeInt(one, 20, Integer.MAX_VALUE), codec));
        reject(() -> codec.objectCodec().decode(changeInt(one, 24, -1), codec));
        reject(() -> codec.objectCodec().decode(changeInt(one, one.length - 4, Integer.MAX_VALUE), codec));
        reject(() -> codec.objectCodec().decode(changeInt(one, one.length - 8, 0), codec));
        byte[] badKey = one.clone();
        badKey[28] = (byte) 0xff;
        reject(() -> codec.objectCodec().decode(badKey, codec));
        byte[] duplicate = codec.objectCodec().encode(fromMap(codec, Map.of("a", fromJava(codec, null), "b", fromJava(codec, null))), codec);
        duplicate[one.length + 4] = duplicate[28];
        reject(() -> codec.objectCodec().decode(duplicate, codec));

        // 根字段、一个列表项、两个嵌套字段共四项，根对象和两级子容器共三层。
        DataObject nested = fromMap(codec, Map.of("k", List.of(Map.of("x", 1, "y", 2))));
        byte[] nestedBytes = codec.objectCodec().encode(nested, codec);
        restricted(new Limits(4096, 2, 1, 2048, 3, 4)).objectCodec().decode(nestedBytes, restricted(new Limits(4096, 2, 1, 2048, 3, 4)));
        for (Limits limits : List.of(new Limits(4096, 2, 1, 2048, 3, 3),
                new Limits(4096, 2, 1, 2048, 2, 4), new Limits(4096, 1, 1, 2048, 3, 4),
                new Limits(4096, 2, 1, 20, 3, 4), new Limits(nestedBytes.length - 1, 2, 1, 2048, 3, 4))) {
            DataCodecRegistry small = restricted(limits);
            reject(() -> small.objectCodec().decode(nestedBytes, small));
            reject(() -> small.objectCodec().encode(nested, small));
        }
        embeddedLimits();
        nestedExactClass();
    }

    private static void embeddedLimits() {
        var small = restricted(new Limits(4096, 2, 4, 2048, 4, 2));
        DataObject pair = fromMap(small, Map.of("x", fromJava(small, null), "y", fromJava(small, null)));
        var wrapped = fromJava(small, pair);
        var wrappedList = fromJava(small, Arrays.asList(null, null));
        reject(() -> fromJava(small, List.of(pair)));
        reject(() -> fromJava(small, List.of(wrapped)));
        reject(() -> fromJava(small, Map.of("k", wrappedList)));
        fromJava(small, List.of(pair.without("x")));

        var shallow = restricted(new Limits(4096, 4, 4, 2048, 2, 10));
        var nested = fromMap(shallow, Map.of("x", List.of()));
        reject(() -> fromJava(shallow, List.of(nested)));
        var existing = fromJava(shallow, List.of(List.of()));
        reject(() -> fromJava(shallow, Map.of("k", existing)));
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
        var codec = registry;
        var nested = fromMap(codec, Map.of("k", list));
        check(nested.get("k").orElseThrow().current() instanceof org.blackhuhu.commandsystem.api.data.JavaValue<?> field && field.type().equals(type)
                && field.type().equals(fromJava(codec, list).type()),
                "嵌套容器应优先使用与顶层相同的精确类型映射");
    }

    private static DataCodecRegistry restricted(Limits limits) {
        var registry = new DataCodecRegistry(limits);
        registry.freeze();
        return registry;
    }

    private static byte[] changeInt(byte[] bytes, int at, int value) {
        return ByteBuffer.wrap(bytes.clone()).putInt(at, value).array();
    }

    private static <T> void structured(DataCodecRegistry codec, DataObject object, DynamicOps<T> ops) {
        T tag = StructuredDataCodec.create(codec).encodeStart(ops, object).getOrThrow();
        DataObject result = StructuredDataCodec.create(codec).parse(ops, tag).getOrThrow();
        check(Arrays.equals(codec.objectCodec().encode(object, codec), codec.objectCodec().encode(result, codec)), "结构化存档往返");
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
