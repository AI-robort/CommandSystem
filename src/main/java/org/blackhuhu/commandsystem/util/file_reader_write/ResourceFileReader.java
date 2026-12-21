package org.blackhuhu.commandsystem.util.file_reader_write;

import net.minecraft.server.packs.resources.Resource;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;

import java.io.IOException;
import java.nio.file.Files;

/** 资源包可能没有物理路径。按原后缀交给本端已登记的 Path 读取器，临时文件仅在调用期间存在。 */
public final class ResourceFileReader {
    private ResourceFileReader() {}

    public static DataObject read(DataFileReader files, Resource resource, String path) throws IOException {
        int dot = path.lastIndexOf('.');
        String suffix = dot > path.lastIndexOf('/') ? path.substring(dot) : "";
        int limit = DataObjectTypeRegister.shared().limits().objectBytes();
        try (var input = resource.open()) {
            byte[] bytes = input.readNBytes(limit + 1);
            if (bytes.length > limit) throw new IOException("资源文件超过数据对象大小限制");
            var temp = Files.createTempFile("commandsystem-", suffix);
            try {
                Files.write(temp, bytes);
                return files.reader(temp);
            } finally {
                Files.deleteIfExists(temp);
            }
        }
    }
}
