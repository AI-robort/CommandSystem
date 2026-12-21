package org.blackhuhu.commandsystem.subsystem.control_pack;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import org.blackhuhu.commandsystem.api.subsystem.control_pack.PackSource;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.subsystem.file_save.RootFiles;
import org.blackhuhu.commandsystem.util.file_reader_write.ResourceFileReader;

import java.io.IOException;

record ResourcePackSource(RootFiles root, ResourceManager resources, ResourceLocation build) implements PackSource {
    private String location(String path) {
        return build.getPath().substring(0, build.getPath().lastIndexOf('/') + 1) + path;
    }

    @Override public String address(String path) {
        return "resource:" + build.getNamespace() + ":" + location(path);
    }

    @Override public DataObject read(String path, DirtyMarkTransfer dirty) throws IOException {
        if (!RootFiles.relativeFile(path)) throw new IllegalArgumentException("无效的资源路径");
        var id = ResourceLocation.tryBuild(build.getNamespace(), location(path));
        if (id == null) return IssuedHandle.error("INVALID_PATH");
        var file = resources.getResource(id);
        if (file.isEmpty()) return IssuedHandle.error("FILE_NOT_FOUND");
        return ResourceFileReader.read(root.files(), file.get(), id.getPath());
    }
}
