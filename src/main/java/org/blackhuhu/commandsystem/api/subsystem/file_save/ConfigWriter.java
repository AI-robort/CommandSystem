package org.blackhuhu.commandsystem.api.subsystem.file_save;

import net.minecraft.resources.ResourceLocation;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.util.Side;

import java.util.List;
import java.util.Map;

/** 仅在本次同步回调及其所属线程内有效。目录一律相对于 config/command_system，用 / 分隔。 */
public interface ConfigWriter {
    Side side();

    /** 读取各命名空间中给定资源目录下的 build.json。返回的清单只用于检查。 */
    Map<ResourceLocation, DataObject> manifests(String folder);

    /** 列出本地目录中已有 build.json 的直属子目录名，不跟随链接。 */
    List<String> localFolders(String folder);

    /**
     * 只在缺失时复制默认清单，再按磁盘上的 build.json 补目录和文件。
     * 只有数据库顶层 build 可传入空目录准备根清单。template 为 null 时仅处理已有本地清单。
     * custom 下的直属包目录由 control_pack 准备。默认文件不能写入烘焙目录。
     */
    void build(String directory, ResourceLocation template);
}
