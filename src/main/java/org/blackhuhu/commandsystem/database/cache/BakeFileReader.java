package org.blackhuhu.commandsystem.database.cache;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.file.RegisterFileCodec;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** 成品沿用项目的整包格式，读取时按协议限额截断超大文件。 */
@Version("1.0")
@RegisterFileCodec("csb")
public final class BakeFileReader implements DataFileReader.Reader {
    @Override public DataObject read(Path file) throws IOException {
        int limit = DataObjectTypeRegister.shared().limits().objectBytes();
        try (var input = Files.newInputStream(file)) {
            byte[] bytes = input.readNBytes(limit + 1);
            if (bytes.length > limit) throw new IOException("烘焙成品超限");
            return BakeSnapshot.decode(bytes);
        }
    }
}
