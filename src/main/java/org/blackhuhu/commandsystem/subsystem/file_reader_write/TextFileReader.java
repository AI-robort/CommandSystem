package org.blackhuhu.commandsystem.subsystem.file_reader_write;

import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.file.RegisterFileCodec;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** 源码和页面按 UTF-8 原文交付。读取不执行脚本，也不展开 import。 */
public abstract class TextFileReader implements DataFileReader.ResourceReader {
    @Version("1.0") @RegisterFileCodec("lua") public static final class Lua extends TextFileReader {}
    @Version("1.0") @RegisterFileCodec("html") public static final class Html extends TextFileReader {}
    @Version("1.0") @RegisterFileCodec("css") public static final class Css extends TextFileReader {}

    @Override public DataObject read(Path file) throws IOException {
        try (var input = Files.newInputStream(file)) {
            return readBytes(input.readNBytes(DataObjectTypeRegister.shared().limits().valueBytes() + 1));
        }
    }

    @Override public DataObject readResource(byte[] bytes) throws IOException { return readBytes(bytes); }

    public static DataObject readBytes(byte[] bytes) throws IOException {
        if (bytes.length > DataObjectTypeRegister.shared().limits().valueBytes()) throw new IOException("文本文件过大");
        var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("content", text));
    }
}
