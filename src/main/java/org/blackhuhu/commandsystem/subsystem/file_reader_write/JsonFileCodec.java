package org.blackhuhu.commandsystem.subsystem.file_reader_write;

import com.google.common.base.Utf8;
import org.blackhuhu.commandsystem.api.data.codec.DataCodecRegistry.Limits;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** 单次 JSON 读写的限额检查。读写器可复用，剩余元素数只属于本次调用。 */
final class JsonFileCodec {
    final Limits limits = DataObjectTypeRegister.shared().limits();
    private int remaining = limits.elements();

    void checkSize(Path file) throws IOException {
        if (Files.size(file) > limits.objectBytes()) throw new IOException("JSON 文件过大");
    }

    void count(int size) throws IOException {
        if (size > remaining) throw new IOException("JSON 元素过多");
        remaining -= size;
    }

    int nextDepth(int depth) throws IOException {
        if (depth >= limits.depth()) throw new IOException("JSON 嵌套过深或有循环引用");
        return depth + 1;
    }

    String text(String value) throws IOException {
        if (Utf8.encodedLength(value) > limits.valueBytes()) throw new IOException("JSON 字符串过长");
        return value;
    }
}
