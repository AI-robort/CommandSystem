package org.blackhuhu.commandsystem.api;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.api.data.codec.LuaDataCodec;
import org.blackhuhu.commandsystem.api.data.codec.RegisterDataCodec;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs;
import org.blackhuhu.commandsystem.util.data_object.BinaryCheck;
import org.blackhuhu.commandsystem.util.data_object.SnapshotCheck;
import org.blackhuhu.commandsystem.util.data_object.ValueCodecCheck;
import org.blackhuhu.commandsystem.util.data_object.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.util.data_object.transport.TransferCheck;
import org.squiddev.cobalt.LuaValue;
import org.squiddev.cobalt.ValueFactory;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromBytes;
import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromJava;
import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromLua;
import static org.blackhuhu.commandsystem.subsystem.data_object_type_register.BuiltinCodecs.fromMap;
import static org.blackhuhu.commandsystem.util.data_object.ValueContainer.of;

public final class DataObjectCheck {
    private static final AtomicInteger constructs = new AtomicInteger();
    private static final AtomicInteger encodes = new AtomicInteger();
    private static final AtomicInteger decodes = new AtomicInteger();

    private record Token(int value) {}

    private static final AtomicInteger luaConstructs = new AtomicInteger();

    @Version("1.1") @RegisterDataCodec(id = "test:token")
    private static class LuaToken implements LuaDataCodec {
        LuaToken() { luaConstructs.incrementAndGet(); }
        public byte[] encodeLua(LuaValue value) { return new byte[]{(byte) value.toInteger()}; }
        public LuaValue decodeLua(byte[] bytes) { return ValueFactory.valueOf(bytes[0]); }
    }

    @Version("1.0") @RegisterDataCodec(id = "test:token")
    private static final class OldLua extends LuaToken {
        OldLua() { throw new AssertionError("落选 Lua 转换器不应构造"); }
    }

    @Version("2.0") @RegisterDataCodec(id = "test:token")
    private static class TokenCodec implements JavaDataCodec.Snapshotting<Token> {
        private TokenCodec() { constructs.incrementAndGet(); }
        public Class<Token> javaType() { return Token.class; }
        public Token copy(Token t) { return t; }
        public byte[] encodeJava(Token t) { encodes.incrementAndGet(); return new byte[]{(byte) t.value()}; }
        public Token decodeJava(byte[] b) { decodes.incrementAndGet(); return new Token(b[0]); }
    }

    @Version("1.0") @RegisterDataCodec(id = "test:token")
    private static final class Old extends TokenCodec {
        Old() { throw new AssertionError("落选实现不应构造"); }
    }

    @Version("1.0") @RegisterDataCodec(id = "test:token", version = 2)
    private static final class SecondFormat extends TokenCodec {}

    @Version("1.0") @RegisterDataCodec(id = "test:automatic", javaType = Token.class)
    private static final class Automatic extends TokenCodec {}

    @Version("1.0") @RegisterDataCodec(id = "test:conflict", javaType = Token.class)
    private static final class Conflict extends TokenCodec {}

    @Version("1.0") @RegisterDataCodec(id = "test:mismatch", javaType = String.class)
    private static final class Mismatch extends TokenCodec {}

    public static void main(String[] args) throws Exception {
        var types = new DataObjectTypeRegister();
        var handlers = Map.of(RegisterDataCodec.class.getName(), types);
        RegistryScan.scan(VersionRegistrationCheck.read(BuiltinCodecs.class.getDeclaredClasses()),
                Dist.DEDICATED_SERVER, "commandsystem", handlers);
        RegistryScan.scan(VersionRegistrationCheck.read(Old.class, TokenCodec.class, LuaToken.class, OldLua.class),
                Dist.DEDICATED_SERVER, "extension", handlers);
        var codec = types.create();
        var type = new DataType("test:token", 1);
        check(constructs.get() == 0, "装配必须保持懒加载");
        var source = fromMap(codec, Map.of("key", new Token(7)));
        check(source.get("key").orElseThrow().toJava(Token.class).equals(new Token(7))
                && source.get("key").orElseThrow().toJava(Token.class).equals(new Token(7))
                && constructs.get() == 0 && encodes.get() == 0, "Java 写入和同类型读取提前创建了编解码器");
        byte[] wire = codec.objectCodec().encode(source, codec);
        codec.objectCodec().encode(source, codec);
        check(encodes.get() == 1, "编码结果复用");
        var restored = codec.objectCodec().decode(wire, codec);
        check(decodes.get() == 0, "解包不解码业务值");
        check(of(restored.get("key").orElseThrow().current()).readJava(codec, Token.class).equals(new Token(7)), "还原 Java 快照");
        of(restored.get("key").orElseThrow().current()).readJava(codec, Token.class);
        check(decodes.get() == 1, "可安全复制的 Java 节点应当复用");
        check(constructs.get() == 1, "同一端复用实例");
        check(luaConstructs.get() == 0, "Java 转换提前创建了 Lua 转换器");
        check(of(restored.get("key").orElseThrow().current()).readLua(codec).toInteger() == 7, "独立 Lua 版本未胜出");
        var fromLua = fromLua(codec, type, ValueFactory.valueOf(9));
        check(of(fromLua).readJava(codec, Token.class).equals(new Token(9)) && luaConstructs.get() == 1,
                "两组转换器应共用协议格式并独立选版");
        var other = types.create();
        var untouched = fromJava(other, new Token(7));
        check(constructs.get() == 1, "显式 Java 导入不应构造转换器");
        of(untouched).encode(other);
        check(constructs.get() == 2, "显式创建的工具编解码器应隔离");

        for (var value : new Object[]{UUID.randomUUID(), new Vec3(1, 2.5, 3), new BlockPos(-1, 123, 2),
                ResourceLocation.parse("test:icon")}) {
            var object = codec.objectCodec().decode(codec.objectCodec().encode(fromMap(codec, Map.of("k", value)), codec), codec);
            check(value.equals(object.get("k").orElseThrow().toJava(value.getClass())), "内置对象往返 " + value.getClass());
        }
        ValueCodecCheck.run();
        SnapshotCheck.run(codec);
        BinaryCheck.run(codec);
        TransferCheck.run(codec);
        StructureCodecCheck.run();
        independentBindings(type);
        automaticBindings(codec);
        RegistryScan.scan(VersionRegistrationCheck.read(SecondFormat.class), Dist.CLIENT, "extension", handlers);
        var versions = types.create();
        var second = new DataType(type.id(), 2);
        check(fromJava(versions, type, new Token(1)).type().equals(type)
                && fromJava(versions, second, new Token(1)).type().equals(second), "不同格式版本应独立登记");
        try {
            fromJava(versions, new Token(1));
            throw new AssertionError("多版本未指定默认项时不能推断类型");
        } catch (IllegalArgumentException expected) {}
        var builtins = DataObjectTypeRegister.builtins().create();
        check(fromMap(builtins, Map.of("k", 1)).get("k").orElseThrow().toJava(Long.class) == 1L, "独立装配");
        System.out.println("DataObjectCheck passed: FML, lazy factories, snapshots, binary, JSON/NBT, transfer");
    }

    private static void automaticBindings(DataCodecRegistry ordinary) throws Exception {
        var types = new DataObjectTypeRegister();
        var rules = Map.of(RegisterDataCodec.class.getName(), types);
        int before = constructs.get();
        RegistryScan.scan(VersionRegistrationCheck.read(Automatic.class), Dist.CLIENT, "auto", rules);
        var codec = types.create();
        var ref = new Token(7);
        var data = new org.blackhuhu.commandsystem.util.data_object.DataObject();
        int writes = encodes.get();
        data.put("key", ref);
        check(data.get("key").orElseThrow().toJava(Token.class) == ref, "单键写入没有保留原始引用");
        data.put(Map.of("key", ref));
        check(constructs.get() == before && encodes.get() == writes, "注册、put 或读取提前调用了转换器");
        var packet = codec.objectCodec().encode(data, codec);
        check(constructs.get() == before + 1 && encodes.get() == writes + 1, "未调用注册的 Java 转换器");
        codec.objectCodec().encode(data, codec);
        check(encodes.get() == writes + 1 && data.get("key").orElseThrow().toJava(Token.class) == ref, "重复编码或丢失原始引用");
        check(of(codec.objectCodec().decode(packet, codec).get("key").orElseThrow().current()).readJava(codec, Token.class).equals(ref), "显式声明的 Java 原始值未正确还原");
        check(ordinary.objectCodec().decode(ordinary.objectCodec().encode(data, ordinary), ordinary).get("key").isEmpty(), "另一注册表借用了先前的自动写出权限");
        RegistryScan.scan(VersionRegistrationCheck.read(Conflict.class), Dist.CLIENT, "auto", rules);
        try {
            types.create();
            throw new AssertionError("同一 Java 类不能有两个自动写出格式");
        } catch (IllegalArgumentException expected) {}
        try {
            RegistryScan.scan(VersionRegistrationCheck.read(Mismatch.class), Dist.CLIENT, "auto", rules);
            throw new AssertionError("声明和实际泛型不一致");
        } catch (RuntimeException expected) {
            check(expected.getCause() instanceof IllegalArgumentException, "未报告类型不符");
        }
    }

    private static void independentBindings(DataType type) {
        var converter = new TokenCodec();
        var first = new DataCodecRegistry();
        var second = new DataCodecRegistry();
        for (var registry : new DataCodecRegistry[]{first, second}) {
            registry.registerJava(type, converter);
            registry.freeze();
        }
        int before = decodes.get();
        check(first.hasJava(type) && first.inferJavaType(new Token(8)).orElseThrow().equals(type), "类型索引");
        var encoder = first;
        var decoder = second;
        var original = fromJava(encoder, new Token(8));
        check(of(original).toJava(Token.class).equals(new Token(8)) && decodes.get() == before,
                "相同表示不应重复解码");
        var received = fromBytes(decoder, type, of(original).encode(encoder));
        check(of(received).readJava(decoder, Token.class).equals(new Token(8)) && decodes.get() == before + 1,
                "应使用调用方传入的编解码器");

        var many = new DataCodecRegistry();
        var next = new DataType(type.id(), 2);
        many.registerJava(type, converter);
        many.registerJava(next, converter);
        many.freeze();
        check(many.inferJavaType(new Token(1)).isEmpty(), "多个格式版本未指定默认项时不能猜测");
        check(fromJava(many, next, new Token(1)).type().equals(next), "手动登记的格式版本可并存");
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
