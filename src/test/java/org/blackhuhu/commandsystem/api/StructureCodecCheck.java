package org.blackhuhu.commandsystem.api;

import com.mojang.serialization.JsonOps;
import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.data.ByteValue;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.api.data.codec.RegisterDataCodec;
import org.blackhuhu.commandsystem.api.data.transport.DataObjectTransfer.Limits;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs;
import org.blackhuhu.commandsystem.util.data_object.DataTypes;
import org.blackhuhu.commandsystem.util.data_object.codec.StructuredDataCodec;
import org.blackhuhu.commandsystem.util.data_object.transport.DataObjectTransfer;

import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromBytes;
import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromMap;
import static org.blackhuhu.commandsystem.util.data_object.ValueContainer.of;

/** 使用真正的注册扫描覆盖内置版本，确认对象、列表和传输入口都经过胜出实现。 */
final class StructureCodecCheck {
    private static int objects, lists, packetsOut, packetsIn, objectsOut, objectsIn, listsOut, listsIn;

    // 格式 1 固定样本 {"items":[true,{"v":"ok"}]}，不依赖待测实现产生期望值。
    private static final byte[] V1 = Base64.getDecoder().decode(
            "AAAAAQAAAAAAAAAAAAAAAAAAAAAAAAABAAAABWl0ZW1zAAAAEmNvbW1hbmRzeXN0ZW06bGlzdAAAAAEAAACFAAAAAgAAABVj"
            + "b21tYW5kc3lzdGVtOmJvb2xlYW4AAAABAAAAAQEAAAAUY29tbWFuZHN5c3RlbTpvYmplY3QAAAABAAAAPwAAAAEAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAQAAAAF2AAAAFGNvbW1hbmRzeXN0ZW06c3RyaW5nAAAAAQAAAAJvaw==");

    @Version("2") @RegisterDataCodec(id = "commandsystem:object", javaType = DataObject.class)
    private static final class ObjectFormat implements DataCodecRegistry.Binary<DataObject> {
        private final BuiltinCodecs.ObjectCodec delegate = new BuiltinCodecs.ObjectCodec();
        ObjectFormat() { objects++; }
        public byte[] encode(DataObject object, DataCodecRegistry codec) {
            if (object.get("items").isPresent()) packetsOut++;
            objectsOut++;
            return delegate.encode(object, codec);
        }
        public DataObject decode(byte[] bytes, DataCodecRegistry codec) {
            objectsIn++;
            var result = delegate.decode(bytes, codec);
            if (result.get("items").isPresent()) packetsIn++;
            return result;
        }
    }

    @Version("2") @RegisterDataCodec(id = "commandsystem:list", javaType = List.class)
    private static final class ListFormat implements DataCodecRegistry.Binary<List<ValueContainer>> {
        private final BuiltinCodecs.ListCodec delegate = new BuiltinCodecs.ListCodec();
        ListFormat() { lists++; }
        public byte[] encode(List<ValueContainer> list, DataCodecRegistry codec) {
            listsOut++;
            return delegate.encode(list, codec);
        }
        public List<ValueContainer> decode(byte[] bytes, DataCodecRegistry codec) {
            listsIn++;
            return delegate.decode(bytes, codec);
        }
    }

    @Version("3") @RegisterDataCodec(id = "commandsystem:object", javaType = DataObject.class)
    private static final class WholeOnly implements DataCodecRegistry.Binary<DataObject> {
        private final BuiltinCodecs.ObjectCodec delegate = new BuiltinCodecs.ObjectCodec();
        public byte[] encode(DataObject object, DataCodecRegistry codec) { return delegate.encode(object, codec); }
        public DataObject decode(byte[] bytes, DataCodecRegistry codec) { return delegate.decode(bytes, codec); }
    }

    @Version("4") @RegisterDataCodec(id = "commandsystem:list", javaType = List.class)
    private static final class InvalidList implements DataCodecRegistry.Binary<List<String>> {
        public byte[] encode(List<String> missing, DataCodecRegistry fields) { throw new AssertionError(); }
        public List<String> decode(byte[] bytes, DataCodecRegistry fields) { throw new AssertionError(); }
    }

    static void run() throws Exception {
        var register = new DataObjectTypeRegister();
        var rules = Map.of(RegisterDataCodec.class.getName(), register);
        RegistryScan.scan(VersionRegistrationCheck.read(ObjectFormat.class, ListFormat.class),
                Dist.DEDICATED_SERVER, "extension", rules);
        RegistryScan.scan(VersionRegistrationCheck.read(BuiltinCodecs.class.getDeclaredClasses()),
                Dist.DEDICATED_SERVER, "commandsystem", rules);
        var codec = register.create();
        var input = fromMap(codec, Map.of("items", List.of(true, Map.of("v", "ok"))));
        check(objects == 0 && lists == 0, "注册和导入不能提前创建结构转换器");
        try (var transfer = new DataObjectTransfer(codec, new Limits(60, 8, 1, 1024, 5000))) {
            DataObject result = null;
            for (var part : transfer.split(input)) {
                var complete = transfer.accept(part);
                if (complete.isPresent()) result = complete.get();
            }
            check(input.equals(result), "分段往返丢失字段");
        }
        check(objects == 1 && lists == 1 && packetsOut == 1 && packetsIn == 1, "整包编解码应各调用一次");
        check(objectsOut == 2 && objectsIn == 2 && listsOut == 1 && listsIn == 1, "嵌套结构绕过注册表");
        check(Arrays.equals(codec.objectCodec().encode(input, codec), V1) && codec.objectCodec().decode(V1, codec).equals(input), "格式 1 字节布局不兼容");
        var json = StructuredDataCodec.create(codec).encodeStart(JsonOps.INSTANCE, input).getOrThrow();
        check(StructuredDataCodec.create(codec).parse(JsonOps.INSTANCE, json).getOrThrow().equals(input)
                && packetsOut == 3 && packetsIn == 3, "结构化存档没有使用整包注册");
        var list = input.get("items").orElseThrow();
        var value = fromBytes(codec, DataTypes.LIST, of(list.current()).encode(codec));
        check(of(value).toJava(List.class).size() == 2 && listsIn == 4 && listsOut == 4,
                "单独转换列表未复用注册实现");

        var raw = new org.blackhuhu.commandsystem.util.data_object.DataObject();
        var child = new org.blackhuhu.commandsystem.util.data_object.DataObject();
        child.put(Map.of("name", "before", "ref", new Object()));
        raw.put(Map.of("child", child, "list", List.of("local"), "map", Map.of("local", 1)));
        var field = raw.get("child").orElseThrow();
        var restored = codec.objectCodec().decode(codec.objectCodec().encode(raw, codec), codec);
        check(restored.values().size() == 1 && field.current() instanceof ByteValue
                && restored.get("child").orElseThrow().toJava(DataObject.class).values().size() == 1,
                "原始子对象应写出，未登记引用和普通 Java 容器应跳过");
        check(field.toJava(DataObject.class) == child, "原始子对象引用丢失");
        child.put(Map.of("name", "after"));
        check(codec.objectCodec().decode(of(field.current()).encode(codec), codec).get("name").orElseThrow().toJava(String.class).equals("after"),
                "子对象被修改后仍复用旧字节");
        var small = register.create(new DataCodecRegistry.Limits(1024, 8, 40, 512, 2, 8));
        reject(() -> small.objectCodec().decode(V1, small));
        reject(() -> small.objectCodec().encode(input, small));
        child.put(Map.of("loop", raw));
        reject(() -> codec.objectCodec().encode(raw, codec));
        reject(() -> field.toLua());
        RegistryScan.scan(VersionRegistrationCheck.read(WholeOnly.class), Dist.CLIENT, "custom", rules);
        var whole = register.create();
        check(Arrays.equals(whole.objectCodec().encode(input, whole), V1) && whole.objectCodec().decode(V1, whole).equals(input), "整包扩展未能读写嵌套结构");
        var shallow = register.create(new DataCodecRegistry.Limits(1024, 8, 40, 512, 2, 8));
        reject(() -> shallow.objectCodec().decode(V1, shallow));
        reject(() -> shallow.objectCodec().encode(input, shallow));
        var few = register.create(new DataCodecRegistry.Limits(1024, 8, 40, 512, 5, 3));
        reject(() -> few.objectCodec().decode(V1, few));
        reject(() -> few.objectCodec().encode(input, few));
        try {
            RegistryScan.scan(VersionRegistrationCheck.read(InvalidList.class), Dist.CLIENT, "bad", rules);
            throw new AssertionError("非字段容器列表通过了扫描");
        } catch (RuntimeException failure) {
            check(failure.getCause() instanceof IllegalArgumentException, "未报告列表元素类型错误");
        }
        System.out.println("StructureCodecCheck OK");
    }

    private static void reject(Runnable call) {
        try { call.run(); } catch (IllegalArgumentException expected) { return; }
        throw new AssertionError("越界或成环的数据被接收");
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
