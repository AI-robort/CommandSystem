package org.blackhuhu.commandsystem.auto_register.data_object_type_register;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.blackhuhu.commandsystem.api.data.codec.JavaDataCodec;
import org.blackhuhu.commandsystem.api.data.codec.RegisterDataCodec;
import org.blackhuhu.commandsystem.api.util.version.Version;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** 数值使用大端序，字符串使用 UTF-8。 */
public final class BuiltinCodecs {
    private BuiltinCodecs() {}

    private static ByteBuffer fixed(byte[] bytes, int length) {
        if (bytes.length != length) throw new IllegalArgumentException("非法数据长度，应为 " + length);
        return ByteBuffer.wrap(bytes);
    }

    public static String text(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("非法 UTF-8", e);
        }
    }

    public static byte[] utf8(String value) {
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(value)) throw new IllegalArgumentException("无效的字符串");
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private abstract static class Immutable<T> implements JavaDataCodec.Snapshotting<T> {
        @Override public T copy(T value) { return value; }
    }

    @Version("1.0.0")
    @RegisterDataCodec(id = "commandsystem:string", defaultForJava = true)
    public static final class Text extends Immutable<String> {
        public Class<String> javaType() { return String.class; }
        public byte[] encodeJava(String value) { return utf8(value); }
        public String decodeJava(byte[] bytes) { return text(bytes); }
    }

    @Version("1.0.0")
    @RegisterDataCodec(id = "commandsystem:boolean", defaultForJava = true)
    public static final class Bool extends Immutable<Boolean> {
        public Class<Boolean> javaType() { return Boolean.class; }
        public byte[] encodeJava(Boolean value) { return new byte[]{(byte) (value ? 1 : 0)}; }
        public Boolean decodeJava(byte[] bytes) {
            int b = fixed(bytes, 1).get();
            if (b != 0 && b != 1) throw new IllegalArgumentException("非法布尔值");
            return b == 1;
        }
    }

    @Version("1.0.0")
    @RegisterDataCodec(id = "commandsystem:long", defaultForJava = true)
    public static final class Integer64 extends Immutable<Long> {
        public Class<Long> javaType() { return Long.class; }
        public byte[] encodeJava(Long value) { return ByteBuffer.allocate(8).putLong(value).array(); }
        public Long decodeJava(byte[] bytes) { return fixed(bytes, 8).getLong(); }
    }

    @Version("1.0.0")
    @RegisterDataCodec(id = "commandsystem:double", defaultForJava = true)
    public static final class Float64 extends Immutable<Double> {
        public Class<Double> javaType() { return Double.class; }
        public byte[] encodeJava(Double value) { return ByteBuffer.allocate(8).putDouble(value).array(); }
        public Double decodeJava(byte[] bytes) { return fixed(bytes, 8).getDouble(); }
    }

    @Version("1.0.0")
    @RegisterDataCodec(id = "commandsystem:bytes", defaultForJava = true)
    public static final class Bytes implements JavaDataCodec.Snapshotting<byte[]> {
        public Class<byte[]> javaType() { return byte[].class; }
        public byte[] copy(byte[] value) { return value.clone(); }
        public byte[] encodeJava(byte[] value) { return value.clone(); }
        public byte[] decodeJava(byte[] bytes) { return bytes.clone(); }
    }

    @Version("1.0.0")
    @RegisterDataCodec(id = "commandsystem:uuid", defaultForJava = true)
    public static final class Identifier extends Immutable<UUID> {
        public Class<UUID> javaType() { return UUID.class; }
        public byte[] encodeJava(UUID value) {
            return ByteBuffer.allocate(16).putLong(value.getMostSignificantBits()).putLong(value.getLeastSignificantBits()).array();
        }
        public UUID decodeJava(byte[] bytes) {
            ByteBuffer data = fixed(bytes, 16);
            return new UUID(data.getLong(), data.getLong());
        }
    }

    @Version("1.0.0")
    @RegisterDataCodec(id = "commandsystem:block_pos", defaultForJava = true)
    public static final class Position implements JavaDataCodec.Snapshotting<BlockPos> {
        public Class<BlockPos> javaType() { return BlockPos.class; }
        public BlockPos copy(BlockPos value) { return value.immutable(); }
        public byte[] encodeJava(BlockPos value) {
            return ByteBuffer.allocate(12).putInt(value.getX()).putInt(value.getY()).putInt(value.getZ()).array();
        }
        public BlockPos decodeJava(byte[] bytes) {
            ByteBuffer data = fixed(bytes, 12);
            return new BlockPos(data.getInt(), data.getInt(), data.getInt());
        }
    }

    @Version("1.0.0")
    @RegisterDataCodec(id = "commandsystem:vec3", defaultForJava = true)
    public static final class Vector extends Immutable<Vec3> {
        public Class<Vec3> javaType() { return Vec3.class; }
        public byte[] encodeJava(Vec3 v) {
            return ByteBuffer.allocate(24).putDouble(v.x).putDouble(v.y).putDouble(v.z).array();
        }
        public Vec3 decodeJava(byte[] bytes) {
            ByteBuffer data = fixed(bytes, 24);
            return new Vec3(data.getDouble(), data.getDouble(), data.getDouble());
        }
    }

    @Version("1.0.0")
    @RegisterDataCodec(id = "commandsystem:resource_location", defaultForJava = true)
    public static final class Resource extends Immutable<ResourceLocation> {
        public Class<ResourceLocation> javaType() { return ResourceLocation.class; }
        public byte[] encodeJava(ResourceLocation value) { return utf8(value.toString()); }
        public ResourceLocation decodeJava(byte[] bytes) {
            String id = text(bytes);
            ResourceLocation value = ResourceLocation.tryParse(id);
            if (value == null || !id.equals(value.toString())) throw new IllegalArgumentException("无效资源键: " + id);
            return value;
        }
    }
}
