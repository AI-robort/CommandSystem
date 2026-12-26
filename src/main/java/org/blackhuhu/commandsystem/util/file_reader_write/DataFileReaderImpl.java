package org.blackhuhu.commandsystem.util.file_reader_write;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatchService;
import org.blackhuhu.commandsystem.event.FileWatchEvents;
import org.jetbrains.annotations.ApiStatus;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 每个实例独立登记读写函数。按最后一个后缀匹配，忽略大小写，同方向重复登记时覆盖。
 * 读取失败时，返回对象的 errorCode 字段为 NO_READER、FILE_NOT_FOUND、READ_FAILED 或 WATCH_FAILED。
 */
public final class DataFileReaderImpl implements DataFileReader {
    private static final System.Logger LOGGER = System.getLogger(DataFileReaderImpl.class.getName());
    private final Map<String, Supplier<? extends Reader>> readers = new ConcurrentHashMap<>();
    private final Map<String, Writer> writers = new ConcurrentHashMap<>();
    private final FileWatchService watcher;

    /** 独立的后缀表。只有带标记读取时才查找调用线程所属端的公共服务。 */
    public DataFileReaderImpl() {
        watcher = null;
    }

    /** 绑定本轮服务，后台读取无需重新推断逻辑端。 */
    public DataFileReaderImpl(FileWatchService watcher) {
        this.watcher = Objects.requireNonNull(watcher);
    }

    @Override
    public void registerReader(String extension, Reader reader) {
        Objects.requireNonNull(reader);
        registerLazyReader(extension, () -> reader);
    }

    /** 保留胜出读取器的具体类型，以便本地和资源读取共享按需加载的实例。 */
    public void registerLazyReader(String extension, Supplier<? extends Reader> factory) {
        readers.put(key(extension), Objects.requireNonNull(factory));
    }

    @ApiStatus.Internal
    public Reader readerFor(String suffix) {
        var factory = readers.get(suffix);
        return factory == null ? null : factory.get();
    }

    /** 取出已安装的写入句柄。注解登记的写入器只在调用 write 时才创建。 */
    @ApiStatus.Internal
    public Writer writerFor(String suffix) {
        return writers.get(suffix);
    }

    @Override
    public void registerWriter(String extension, Writer writer) {
        writers.put(key(extension), writer);
    }

    private static String key(String extension) {
        if (extension.isBlank() || extension.contains(".") || extension.contains("/") || extension.contains("\\")) {
            throw new IllegalArgumentException("请填写不带点和路径的文件后缀");
        }
        return extension.toLowerCase(Locale.ROOT);
    }

    @ApiStatus.Internal
    public static String extension(Path file) {
        if (file.getFileName() == null) return "";
        String name = file.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
    }

    @Override
    public DataObject reader(Path file) {
        return reader(file, null);
    }

    @Override
    public Optional<DataObject> readIfPresent(Path file) throws IOException {
        Reader reader = readerFor(extension(file));
        if (reader == null) throw new IOException("未注册文件读取器 " + file);
        try {
            var data = reader.read(file);
            if (data == null) throw new IOException("文件读取器未返回数据 " + file);
            return Optional.of(data);
        } catch (NoSuchFileException | FileNotFoundException missing) {
            if (Files.notExists(file)) return Optional.empty();
            throw missing;
        }
    }

    @Override
    public DataObject reader(Path file, DirtyMarkTransfer dirtyMark) {
        var factory = readers.get(extension(file));
        if (factory == null) return error("NO_READER");
        if (dirtyMark != null) {
            try {
                FileWatchService service = watcher != null ? watcher : FileWatchEvents.watcher();
                service.watch(file, dirtyMark);
            } catch (IOException | RuntimeException failure) {
                LOGGER.log(System.Logger.Level.DEBUG, "登记文件监听失败 " + file, failure);
                return error("WATCH_FAILED");
            }
        }
        try {
            DataObject result = factory.get().read(file);
            return result != null ? result : error("READ_FAILED");
        } catch (NoSuchFileException | FileNotFoundException missing) {
            return error("FILE_NOT_FOUND");
        } catch (IOException | RuntimeException failure) {
            LOGGER.log(System.Logger.Level.DEBUG, "文件读取失败 " + file, failure);
            return error("READ_FAILED");
        }
    }

    private static DataObject error(String code) {
        return new org.blackhuhu.commandsystem.util.data_object.DataObject(Map.of("errorCode", code));
    }

    @Override
    public boolean write(Path file, DataObject data) {
        Writer writer = writerFor(extension(file));
        if (writer == null) return false;
        try {
            writer.write(file, data);
            return true;
        } catch (IOException | RuntimeException failure) {
            LOGGER.log(System.Logger.Level.DEBUG, "文件写入失败 " + file, failure);
            return false;
        }
    }
}
