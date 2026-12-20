package org.blackhuhu.commandsystem.database.cache;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.file.RegisterFileCodec;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

@Version("1.0")
@RegisterFileCodec("csb")
public final class BakeFileWriter implements DataFileReader.Writer {
    @Override public void write(Path file, DataObject data) throws IOException {
        byte[] bytes = BakeSnapshot.encode(data);
        if (bytes == null) throw new IOException("烘焙成品包含运行期引用");
        Path directory = Files.createDirectories(file.toAbsolutePath().getParent());
        Path staging = Files.createTempFile(directory, "bake-", ".tmp");
        try {
            Files.write(staging, bytes);
            try {
                Files.move(staging, file, ATOMIC_MOVE, REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(staging, file, REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(staging);
        }
    }
}
