package org.blackhuhu.commandsystem.subsystem.control_pack;

import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.subsystem.control_pack.PackSource;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.subsystem.file_save.defaults.BuildFiles;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;

/** 每次扫描为一个本地包建立一个来源。文件网按来源实例区分目录和清单代次。 */
final class LocalPackSource implements PackSource {
    private final Path root;
    private final DataFileReader files;
    private final String folder;

    LocalPackSource(Path root, DataFileReader files, String folder) {
        this.root = root;
        this.files = files;
        this.folder = folder;
    }

    @Override public String address(String path) {
        return ControlPack.KEY + ":" + folder + "/" + path;
    }

    File relativeFile(String path) throws IOException {
        var checked = BuildFiles.checkedPackFile(root, folder, path);
        return root.relativize(checked).toFile();
    }

    Path checked(String path) throws IOException {
        return BuildFiles.checkedPackFile(root, folder, path);
    }

    @Override public DataObject read(String path, DirtyMarkTransfer dirty) {
        Path target;
        try {
            target = checked(path);
        } catch (IOException invalid) {
            throw new IllegalArgumentException("控制包目录或文件无法安全定位 " + path, invalid);
        }
        return files.reader(target, dirty);
    }
}
