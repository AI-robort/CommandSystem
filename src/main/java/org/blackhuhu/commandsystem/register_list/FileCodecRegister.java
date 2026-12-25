package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.neoforge.common.util.Lazy;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader.Reader;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader.Writer;
import org.blackhuhu.commandsystem.event.FileWatchEvents;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.file_reader_write.DataFileReaderImpl;
import org.blackhuhu.commandsystem.util.infrastructure.RegistrationFactory;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.blackhuhu.commandsystem.version.VersionManager.Entry;
import org.jetbrains.annotations.ApiStatus;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/** 扫描时按后缀分别选取读写工厂。每端装配自己的懒加载句柄。 */
public final class FileCodecRegister {
    private FileCodecRegister() {}

    private record ReadCodec(String suffix, Supplier<? extends Reader> factory) {
        Reader resolve(Side side) { return FileWatchEvents.reader(side, suffix); }
    }

    private static final Map<String, Entry<ReadCodec>> READERS = new HashMap<>();
    private static final Map<String, Entry<Supplier<? extends Writer>>> WRITERS = new HashMap<>();
    private static final VersionManager<String, ReadCodec> READ_VERSIONS =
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
                    new ReadCodec(extension, RegistrationFactory.factory(type.asSubclass(Reader.class)))));
        } else {
            WRITE_VERSIONS.register(extension, new Entry<>(version, modId, owner,
                    RegistrationFactory.factory(type.asSubclass(Writer.class))));
        }
    }

    /** 固定成品在下属方法登记时选择胜出的读声明。没有注解声明时也允许本端手动登记。 */
    @ApiStatus.Internal
    public static Function<Side, Reader> productReader(Path product) {
        String suffix = DataFileReaderImpl.extension(product);
        var selected = READERS.get(suffix);
        return selected == null ? side -> FileWatchEvents.reader(side, suffix) : selected.declaration()::resolve;
    }

    public static void install(DataFileReader files) {
        READERS.forEach((key, entry) -> {
            var reader = Lazy.of(entry.declaration().factory());
            if (files instanceof DataFileReaderImpl local) local.registerLazyReader(key, reader::get);
            else files.registerReader(key, path -> reader.get().read(path));
        });
        WRITERS.forEach((key, entry) -> {
            var writer = Lazy.of(entry.declaration());
            files.registerWriter(key, (path, data) -> writer.get().write(path, data));
        });
    }
}
