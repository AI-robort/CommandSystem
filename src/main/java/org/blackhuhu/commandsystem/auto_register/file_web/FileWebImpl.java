package org.blackhuhu.commandsystem.auto_register.file_web;

import org.blackhuhu.commandsystem.api.database.RegisterDatabase;
import org.blackhuhu.commandsystem.api.sub_system.file_web.FileWeb;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.util.file_web.FileWebRuntime;
import org.blackhuhu.commandsystem.util.file_web.FileWebView;

/** 文件网的数据库注册入口。每次获取都使用调用方当前的会话。 */
@Version("1.0.0")
@RegisterDatabase(key = FileWeb.KEY, side = Side.COMMON)
public final class FileWebImpl extends FileWebView {
    public FileWebImpl() {}

    private FileWebImpl(FileWebRuntime runtime, FileWebRuntime.Session database) {
        super(runtime, database);
    }

    @Override public FileWebImpl bound(FileWebRuntime runtime, FileWebRuntime.Session database) {
        return new FileWebImpl(runtime, database);
    }
}
