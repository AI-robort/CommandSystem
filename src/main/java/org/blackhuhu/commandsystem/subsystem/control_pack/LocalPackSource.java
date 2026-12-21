package org.blackhuhu.commandsystem.subsystem.control_pack;

import org.blackhuhu.commandsystem.api.subsystem.control_pack.PackSource;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.subsystem.file_save.RootFiles;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;

record LocalPackSource(RootFiles root, String directory) implements PackSource {
    @Override public String address(String path) {
        return "control_pack:" + directory + "/" + path;
    }

    File relativeFile(String path) throws IOException {
        if (!RootFiles.relativeFile(path) || !RootFiles.relativeFile(directory)) throw new IllegalArgumentException("无效的控制包路径");
        var file = new File("custom/" + directory, path);
        // 根目录允许指向根内的链接，控制包还需限制到本包，含目录连接和缺失文件的父目录。
        Path expected = root.root().toRealPath().resolve(file.toPath());
        if (!root.checkedPath(file).equals(expected)) throw new IllegalArgumentException("控制包路径跨越链接");
        return file;
    }

    @Override public DataObject read(String path, DirtyMarkTransfer dirty) throws IOException {
        Path target = root.root().resolve(relativeFile(path).toPath());
        if (root.watcher() != null) root.watcher().watch(target, dirty);
        return root.files().reader(target);
    }
}
