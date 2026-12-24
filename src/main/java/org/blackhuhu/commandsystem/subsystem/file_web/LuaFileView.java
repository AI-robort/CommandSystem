package org.blackhuhu.commandsystem.subsystem.file_web;

import org.blackhuhu.commandsystem.api.subsystem.lua.LuaFile;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_web.FileWebImport;
import org.blackhuhu.commandsystem.database.file_web.FileWebStorage;
import org.jetbrains.annotations.ApiStatus;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 包装已获准的节点。各格式只定义源码及依赖，完整文件网仍由原节点提供。 */
@ApiStatus.Internal
public abstract class LuaFileView implements LuaFile {
    protected final FileWebImport file;

    protected LuaFileView(FileWebImport file) { this.file = file; }

    protected final void check() { file.path(); }
    public final String address() { return FileWebStorage.address(file); }

    @Override public String path() { return file.path(); }
    @Override public DataObject data() { return file.data(); }
    @Override public List<String> imports() { return file.imports(); }
    @Override public List<FileWebImport> parents() { return file.parents(); }
    @Override public List<FileWebImport> children() { return file.children(); }
    @Override public Optional<FileWebImport> getNickname(String name) { return file.getNickname(name); }

    @Override public final String getLuaSource() { check(); return source(); }
    @Override public final Map<String, LuaFile> getLuaImports() { check(); return dependencies(); }

    protected abstract String source();
    protected abstract Map<String, LuaFile> dependencies();
}
