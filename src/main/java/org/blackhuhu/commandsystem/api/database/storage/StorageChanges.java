package org.blackhuhu.commandsystem.api.database.storage;

import org.blackhuhu.commandsystem.api.database.cache.BakeFunction;
import org.blackhuhu.commandsystem.api.database.cache.BakePort;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;

import java.nio.file.Path;
import java.util.concurrent.CompletionStage;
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
     * 由数据桥按需读取一个公共成品。命中时只调用本次读取器，缺失、失效或无法解析时
     * 由本端后端合并生成，再分别读取。不会自动注册启动任务，也不会回退到原始数据。
     * 混合读取应在取得结果后再合入本次账号数据。
     *
     * @param product 存储作者确定的成品路径，直接位于 build.BAKE 或本端一级目录
     * @param generate 同一成品共用的生成逻辑，不得捕获账号、请求或权限。可声明来源及有效性
     * @param read 只读取成品，读取失败抛出 IOException。每次调用独立交付数据
     * @param dirty 本桥的标记，仅订阅该成品与声明的来源。传 null 表示不订阅
     * @return 异步读取结果。来源缺失、生成失败和读取失败等情况返回带 errorCode 的对象
     */
    CompletionStage<DataObject> readBaked(Path product, BakeFunction generate, DataFileReader.Reader read,
                                         DirtyMarkTransfer dirty);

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
