package org.blackhuhu.commandsystem.subsystem.file_web;

import org.blackhuhu.commandsystem.api.database.file.FileWebParser;
import org.blackhuhu.commandsystem.api.subsystem.file_web.RegisterFileWebParser;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;

import java.util.List;

/** 当前样式表是文件网叶节点，保留读取器返回的 UTF-8 原文。 */
@Version("1.0")
@RegisterFileWebParser("css")
public final class CssWebParser implements FileWebParser {
    @Override public List<Import> parse(DataObject file) { return List.of(); }
}
