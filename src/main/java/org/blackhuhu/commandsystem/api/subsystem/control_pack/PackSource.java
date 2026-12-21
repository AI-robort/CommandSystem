package org.blackhuhu.commandsystem.api.subsystem.control_pack;

import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;

import java.io.IOException;

/** 一份控制包的文件来源。路径相对于 build.json 所在目录。 */
public interface PackSource {
    /** 返回可随快照传输的逻辑地址，保留来源和包根。 */
    String address(String path);

    /** 使用本端后缀读取器解析文件，来源发生变化时通知仍有效的读取者。 */
    DataObject read(String path, DirtyMarkTransfer dirty) throws IOException;
}
