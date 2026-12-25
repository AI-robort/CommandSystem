package org.blackhuhu.commandsystem.api.subsystem.file_save;

import net.minecraft.resources.ResourceLocation;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.util.Side;

import java.util.List;
import java.util.Map;

/** 仅在本次同步回调及其所属线程内有效。目录一律相对于 config/command_system，用 / 分隔。 */
public interface ConfigWriter {
    Side side();

    /**
     * 只查资源根清单中本端的直接键，经已注册句柄读取文件内容。同步返回本次读取结果。
     * 未配置或只在另一端配置时返回 KEY_NOT_FOUND，其他错误保留读取结果的 errorCode。
     */
    DataObject get(String key);

    /** 读取各命名空间中给定资源目录下的 build.json。返回的清单只用于检查。 */
    Map<ResourceLocation, DataObject> manifests(String folder);

    /** 列出本地目录中已有 build.json 的直属子目录名，不跟随链接。 */
    List<String> localFolders(String folder);

    /**
     * 只有 command_system 文件模块可传入空目录，按固定根清单中的本端配置补缺，不复制清单。
     * 普通模板只在缺失时复制，再按本地 build.json 补缺。
     * template 为 null 时仅处理已有本地清单。
     * builtin 下只有 control_pack 可按资源目录导出内置包，不读取导出清单。
     * 默认文件不能写入 custom 控制包或烘焙目录。
     */
    void build(String directory, ResourceLocation template);
}
