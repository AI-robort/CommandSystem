package org.blackhuhu.commandsystem.api.database.file;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatchService;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;

/**
 * 读取和写入分别按文件后缀注册和查找。后缀不带前导点，例如 {@code png}。
 * 同一后缀可以只注册读取、只注册写入，也可以分别注册两者。
 */
public interface DataFileReader {
    /** 在读取注册表中登记函数，不影响同一后缀的写入函数。 */
    void registerReader(String extension, Reader reader);

    /** 在写入注册表中登记函数，不影响同一后缀的读取函数。 */
    void registerWriter(String extension, Writer writer);

    /**
     * 按文件后缀查找读取函数，成功时返回解析出的数据，不新增监听。
     * 未找到读取函数或读取失败时，返回带错误码的 {@link DataObject}。
     */
    DataObject reader(Path file);

    /**
     * 供持久化读取使用。文件缺失时返回空，未注册格式或解析失败时抛出 IOException。
     * 不登记监听，文件中的 errorCode 等业务字段保持原义。
     */
    Optional<DataObject> readIfPresent(Path file) throws IOException;

    /**
     * 先登记文件监听并关联脏标记，再按 {@link #reader(Path)} 的规则读取。
     * 监听登记失败时返回带错误码的 {@link DataObject}。
     *
     * <p>由本端公共 {@link FileWatchService} 弱引用标记，同一文件与同一标记重复关联只登记一次。
     * 确认文件创建、内容变化或删除时，对所有仍有效的关联标记调用
     * {@link DirtyMarkTransfer#markDirty()}。置净由标记持有方负责。
     */
    DataObject reader(Path file, DirtyMarkTransfer dirtyMark);

    /**
     * 只查写入注册表。写入完成返回 true，写入时发生 {@link IOException} 返回 false。
     * 没有匹配的写入函数时返回 false，不创建或修改文件。
     */
    boolean write(Path file, DataObject data);

    @FunctionalInterface
    interface Reader {
        /** 读取文件并返回解析结果。文件不存在、读取失败或内容损坏时抛出 IOException。 */
        DataObject read(Path file) throws IOException;
    }

    /** 可从资源包直接建网的读取器。按本端后缀复用同一实例，读取时无需创建临时文件。 */
    interface ResourceReader extends Reader {
        DataObject readResource(byte[] bytes) throws IOException;
    }

    @FunctionalInterface
    interface Writer {
        /** 将数据按对应格式写入目标文件。编码或写入失败时抛出 IOException。 */
        void write(Path file, DataObject data) throws IOException;
    }
}
