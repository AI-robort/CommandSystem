package org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;

import java.io.File;
import java.util.Optional;


public interface FileModule extends DataStorage {
    /** 把模块内的相对请求解析成相对于文件系统根目录的路径。空结果表示本次无法定位。 */
    Optional<File> resolve(String request);


}