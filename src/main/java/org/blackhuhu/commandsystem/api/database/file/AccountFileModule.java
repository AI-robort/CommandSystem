package org.blackhuhu.commandsystem.api.database.file;

import org.blackhuhu.commandsystem.api.database.table.DataNode;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;

import java.io.File;
import java.util.Optional;

/** 路径依赖账号状态的文件模块。没有经过本次授权的节点时不提供路径。 */
public interface AccountFileModule extends FileModule {
    Optional<File> resolve(DataNode node, String request);

    @Override default Optional<File> resolve(String request) { return Optional.empty(); }
}
