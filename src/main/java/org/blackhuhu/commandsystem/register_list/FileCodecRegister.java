package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.neoforge.common.util.Lazy;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader.Reader;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader.Writer;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;
import org.blackhuhu.commandsystem.util.file_reader_write.DataFileReaderImpl;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.blackhuhu.commandsystem.version.VersionManager.Entry;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/** 扫描时按后缀分别选取读写工厂。每端装配自己的懒加载句柄。 */
public final class FileCodecRegister {
    private FileCodecRegister() {}

    private static final Map<String, Entry<Supplier<? extends Reader>>> READERS = new HashMap<>();
    private static final Map<String, Entry<Supplier<? extends Writer>>> WRITERS = new HashMap<>();
    private static final VersionManager<String, Supplier<? extends Reader>> READ_VERSIONS =
            new VersionManager<>("file/read", READERS);
    private static final VersionManager<String, Supplier<? extends Writer>> WRITE_VERSIONS =
            new VersionManager<>("file/write", WRITERS);

    static void onScan(ModFileScanData.AnnotationData data, Dist dist, String modId, String version)
            throws ClassNotFoundException {
        String owner = data.clazz().getClassName();
        String extension = ((String) data.annotationData().get("value")).toLowerCase(Locale.ROOT);
        Class<?> type = Class.forName(owner, false, Thread.currentThread().getContextClassLoader());
        boolean reader = Reader.class.isAssignableFrom(type);
        boolean writer = Writer.class.isAssignableFrom(type);
        if (reader == writer) throw new IllegalArgumentException("文件注册类必须只实现 Reader 或 Writer 之一 " + owner);
        if (reader) {
            READ_VERSIONS.register(extension, new Entry<>(version, modId, owner,
                    RegistrationFactory.factory(type.asSubclass(Reader.class))));
        } else {
            WRITE_VERSIONS.register(extension, new Entry<>(version, modId, owner,
                    RegistrationFactory.factory(type.asSubclass(Writer.class))));
        }
    }

    public static void install(DataFileReader files) {
        READERS.forEach((key, entry) -> {
            var reader = Lazy.of(entry.declaration());
            if (files instanceof DataFileReaderImpl local) local.registerLazyReader(key, reader::get);
            else files.registerReader(key, path -> reader.get().read(path));
        });
        WRITERS.forEach((key, entry) -> {
            var writer = Lazy.of(entry.declaration());
            files.registerWriter(key, (path, data) -> writer.get().write(path, data));
        });
    }
}
