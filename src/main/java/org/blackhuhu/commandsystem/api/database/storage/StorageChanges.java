package org.blackhuhu.commandsystem.api.database.storage;

import org.blackhuhu.commandsystem.api.database.cache.BakeFunction;
import org.blackhuhu.commandsystem.api.database.cache.BakePort;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;

import java.nio.file.Path;
import java.util.function.BooleanSupplier;

/** 本端当前存储路径的公共依赖。在 init 中取得，不持有账号或已签发的桥。 */
public interface StorageChanges {
    /** 公共内存完成修改后调用。桥内应优先使用 table.markSharedDirty 以便成功提交后再通知。 */
    void markDirty();

    /** 向另一个存储中读取本项的桥登记依赖。仅弱引用该桥的脏标记。 */
    void watch(DirtyMarkTransfer reader);

    /** 依赖普通本地文件，确认内容变化后将本项置脏。 */
    void watchFile(Path file);

    /** 本项依赖游戏资源。资源重载时通知读取者，并重新调用已登记的烘焙检查。 */
    void watchResources();

    /**
     * 在烘焙检查中登记原文件、build.BAKE 下的成品和额外依赖。即使成品有效也要登记。
     * 文件缺失、内容变化或首次检查发现原文件更新时，通过原端口提交生成函数。
     * 生成函数应在返回之前完成本次写入，失败时抛出异常。
     */
    void watchBake(BakePort port, Path source, Path product, BakeFunction generate, Path... dependencies);

    /** 另由业务核对成品版本或内容。有效性检查和生成函数都在本端烘焙线程执行。 */
    void watchBake(BakePort port, Path source, Path product, BooleanSupplier valid,
                   BakeFunction generate, Path... dependencies);
}
