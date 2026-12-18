package org.blackhuhu.commandsystem.api;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.data.DataType;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.api.data.codec.LuaDataCodec;
import org.blackhuhu.commandsystem.api.data.codec.RegisterDataCodec;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.auto_register.data_object_type_register.BuiltinCodecs;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.data_object.BinaryCheck;
import org.blackhuhu.commandsystem.util.data_object.SnapshotCheck;
import org.blackhuhu.commandsystem.util.data_object.ValueVersionCheck;
import org.blackhuhu.commandsystem.util.data_object.codec.DataCodecRegistry;
import org.blackhuhu.commandsystem.util.data_object.transport.TransferCheck;
import org.squiddev.cobalt.LuaValue;
import org.squiddev.cobalt.ValueFactory;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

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

    public static void main(String[] args) throws Exception {
        var types = new DataObjectTypeRegister();
        var handlers = Map.of(RegisterDataCodec.class.getName(), types);
        AutoRegistry.scan(VersionRegistrationCheck.read(BuiltinCodecs.class.getDeclaredClasses()),
                Dist.DEDICATED_SERVER, "commandsystem", handlers);
        AutoRegistry.scan(VersionRegistrationCheck.read(Old.class, TokenCodec.class, LuaToken.class, OldLua.class),
                Dist.DEDICATED_SERVER, "extension", handlers);
        var codec = types.create();
        var registry = codec.registry();
        var type = new DataType("test:token", 1);
        check(registry.hasJava(type), "Java 类型索引");
        check(registry.inferJavaType(new Token(7)).orElseThrow().equals(type), "类型推断");
        check(constructs.get() == 0, "装配和类型推断必须保持懒加载");
        var source = codec.fromMap(Map.of("key", new Token(7)));
        check(constructs.get() == 1 && encodes.get() == 1, "首次 Java 写入即编码并隔离原始输入");
        byte[] wire = codec.encode(source);
        codec.encode(source);
        check(encodes.get() == 1, "编码结果复用");
        var restored = codec.decode(wire);
        check(decodes.get() == 0, "解包不解码业务值");
        check(restored.get("key", Token.class).equals(new Token(7)), "还原 Java 快照");
        restored.get("key", Token.class);
        check(decodes.get() == 2, "每次从二进制快照独立解码 Java 数据");
        check(constructs.get() == 1, "同一端复用实例");
        check(registry.hasLua(type) && luaConstructs.get() == 0, "Java 转换提前创建了 Lua 转换器");
        check(registry.toLua(restored.getDataValue("key")).toInteger() == 7, "独立 Lua 版本未胜出");
        var fromLua = registry.fromLua(type, ValueFactory.valueOf(9));
        check(registry.toJava(fromLua, Token.class).equals(new Token(9)) && luaConstructs.get() == 1,
                "两组转换器应共用协议格式并独立选版");
        var other = types.create().registry();
        other.fromJava(new Token(7)).bytes();
        check(constructs.get() == 2, "另一端独立构造");

        for (var value : new Object[]{UUID.randomUUID(), new Vec3(1, 2.5, 3), new BlockPos(-1, 123, 2),
                ResourceLocation.parse("test:icon")}) {
            var object = codec.decode(codec.encode(codec.fromMap(Map.of("k", value))));
            check(value.equals(object.get("k", value.getClass())), "内置对象往返 " + value.getClass());
        }
        ValueVersionCheck.run();
        SnapshotCheck.run(codec);
        BinaryCheck.run(codec);
        TransferCheck.run(codec);
        independentBindings(type);
        AutoRegistry.scan(VersionRegistrationCheck.read(SecondFormat.class), Dist.CLIENT, "extension", handlers);
        var versions = types.create().registry();
        var second = new DataType(type.id(), 2);
        check(versions.hasJava(second) && versions.hasJava(type)
                && versions.inferJavaType(new Token(1)).isEmpty(), "不同格式版本应独立登记");
        check(DataObjectTypeRegister.builtins().create().fromMap(Map.of("k", 1)).getInt("k") == 1, "独立装配");
        System.out.println("DataObjectCheck passed: FML, lazy factories, snapshots, binary, JSON/NBT, transfer");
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
        var original = first.fromJava(new Token(8));
        check(second.toJava(original, Token.class).equals(new Token(8)) && decodes.get() == before + 1,
                "即便手动复用同一转换器，也不能跨端读取来源快照");

        var many = new DataCodecRegistry();
        var next = new DataType(type.id(), 2);
        many.registerJava(type, converter);
        many.registerJava(next, converter);
        many.freeze();
        check(many.inferJavaType(new Token(1)).isEmpty(), "多个格式版本未指定默认项时不能猜测");
        check(many.fromJava(next, new Token(1)).type().equals(next), "手动登记的格式版本可并存");
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
