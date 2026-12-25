package org.blackhuhu.commandsystem.util.file_reader_write;

import net.minecraft.server.packs.resources.Resource;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.subsystem.file_reader_write.JsonFileReader;
import org.blackhuhu.commandsystem.subsystem.file_reader_write.TextFileReader;
import org.jetbrains.annotations.ApiStatus;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Locale;

/** 内置资源格式直接从包内字节解析，仅兼容只支持 Path 的其他读取器时使用临时文件。 */
public final class ResourceFileReader {
    private ResourceFileReader() {}

    private static DataFileReader.ResourceReader memoryReader(DataFileReader files, String suffix) {
        if (files instanceof DataFileReaderImpl local
                && local.readerFor(suffix) instanceof DataFileReader.ResourceReader memory) return memory;
        return null;
    }

    public static boolean inMemory(DataFileReader files, String suffix) {
        return switch (suffix) {
            case "json", "lua", "html", "css" -> true;
            default -> memoryReader(files, suffix) != null;
        };
    }

    public static DataObject read(DataFileReader files, Resource resource, String path) throws IOException {
        return parse(files, bytes(resource), path);
    }

    /** 包内资源比较和解析共用同一次有界读取。 */
    @ApiStatus.Internal
    public static byte[] bytes(Resource resource) throws IOException {
        int limit = DataObjectTypeRegister.shared().limits().objectBytes();
        try (var input = resource.open()) {
            byte[] bytes = input.readNBytes(limit + 1);
            if (bytes.length > limit) throw new IOException("资源文件超过数据对象大小限制");
            return bytes;
        }
    }

    @ApiStatus.Internal
    public static DataObject parse(DataFileReader files, byte[] bytes, String path) throws IOException {
        int dot = path.lastIndexOf('.');
        String suffix = dot > path.lastIndexOf('/') ? path.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
        var memory = memoryReader(files, suffix);
        if (memory != null) return memory.readResource(bytes);
        if (suffix.equals("json")) return JsonFileReader.readBytes(bytes);
        if (suffix.equals("lua") || suffix.equals("html") || suffix.equals("css"))
            return TextFileReader.readBytes(bytes);
        var temp = Files.createTempFile("commandsystem-", suffix.isEmpty() ? "" : "." + suffix);
        try {
            Files.write(temp, bytes);
            return files.reader(temp);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
