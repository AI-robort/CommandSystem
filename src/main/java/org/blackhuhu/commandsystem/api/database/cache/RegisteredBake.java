package org.blackhuhu.commandsystem.api.database.cache;

import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.jetbrains.annotations.ApiStatus;

import java.nio.file.Path;

/** 本端登记完成的生成方法。读写器分开延迟加载。 */
@ApiStatus.Internal
public interface RegisteredBake extends BakeFunction {
    /** 固定目标在扫描时已关联读取器。仅接口动态提供的目标需要按本次路径匹配。无匹配时返回 null。 */
    DataFileReader.Reader reader(Path product);

    /** 检查是否具备生成能力，不创建写入器。底层自行生成的 BakeFunction 无需文件编码器。 */
    boolean canWrite();
}
