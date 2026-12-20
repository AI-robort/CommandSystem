package org.blackhuhu.commandsystem.util.data_object.codec;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/** JSON 和 NBT 共享同一无损表示。每段 Base64 均为 ASCII，长度小于 NBT 单个字符串的上限。 */
public final class StructuredDataCodec {
    private static final int CHUNK_BYTES = 36 * 1024;
    private static final int CHUNK_CHARS = CHUNK_BYTES / 3 * 4;

    private StructuredDataCodec() {}

    public static Codec<DataObject> create(DataCodecRegistry codec) {
        int maxBytes = codec.limits().objectBytes();
        int maxChunks = Math.ceilDiv(maxBytes, CHUNK_BYTES);
        return Codec.string(4, CHUNK_CHARS).listOf(1, maxChunks).flatXmap(
                chunks -> decode(codec, chunks, maxBytes), object -> encode(codec, object));
    }

    private static DataResult<List<String>> encode(DataCodecRegistry codec, DataObject object) {
        try {
            byte[] bytes = codec.objectCodec().encode(object, codec);
            List<String> chunks = new ArrayList<>();
            for (int start = 0; start < bytes.length;) {
                int end = start + Math.min(bytes.length - start, CHUNK_BYTES);
                chunks.add(Base64.getEncoder().encodeToString(Arrays.copyOfRange(bytes, start, end)));
                start = end;
            }
            return DataResult.success(chunks);
        } catch (IllegalArgumentException ex) {
            return DataResult.error(() -> "对象编码失败 " + ex.getMessage());
        }
    }

    private static DataResult<DataObject> decode(DataCodecRegistry codec, List<String> chunks, int maxBytes) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (int i = 0; i < chunks.size(); i++) {
                String chunk = chunks.get(i);
                int available = Math.min(CHUNK_BYTES, maxBytes - out.size());
                if (chunk.length() % 4 != 0 || chunk.length() > Math.ceilDiv(available, 3) * 4) {
                    return DataResult.error(() -> "Base64 分段长度非法");
                }
                byte[] decoded = Base64.getDecoder().decode(chunk);
                if (decoded.length > available || i < chunks.size() - 1 && decoded.length != CHUNK_BYTES) {
                    return DataResult.error(() -> "分段不完整或超出对象限额");
                }
                out.writeBytes(decoded);
            }
            return DataResult.success(codec.objectCodec().decode(out.toByteArray(), codec));
        } catch (IllegalArgumentException ex) {
            return DataResult.error(() -> "对象解码失败 " + ex.getMessage());
        }
    }
}
