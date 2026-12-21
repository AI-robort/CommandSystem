package org.blackhuhu.commandsystem.database.table;

import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Optional;

/** 一张表的配置目录。只接受模块给出的相对文件名，格式交给本端的文件读写器。 */
record ConfigFiles(Path root, DataFileReader files) {
    Path resolve(String name) {
        if (name.isBlank() || name.contains(":") || name.contains("\\"))
            throw new IllegalArgumentException("配置文件须使用相对路径 " + name);
        Path file = root;
        for (String part : name.split("/", -1)) {
            if (part.isBlank() || !part.equals(part.strip()) || part.endsWith("."))
                throw new IllegalArgumentException("无效的配置文件路径 " + name);
            file = file.resolve(part);
        }
        return file;
    }

    private void checkLinks(Path file) throws IOException {
        // 从表目录开始逐级检查已有路径，包括 Windows 的目录联接。
        Path current = root.getParent();
        for (Path part : current.relativize(file)) {
            current = current.resolve(part);
            try {
                var entry = Files.readAttributes(current, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (entry.isSymbolicLink() || entry.isOther())
                    throw new IOException("配置路径包含链接或特殊文件 " + current);
            } catch (NoSuchFileException missing) {
                return;
            }
        }
    }

    Optional<DataObject> read(String name) {
        Path file = resolve(name);
        try {
            checkLinks(file);
            return files.readIfPresent(file);
        } catch (IOException failure) {
            throw new UncheckedIOException("读取配置文件失败 " + file, failure);
        }
    }

    void write(Path file, DataObject data) {
        try {
            checkLinks(file);
            Files.createDirectories(file.getParent());
        } catch (IOException failure) {
            throw new UncheckedIOException("准备配置文件失败 " + file, failure);
        }
        if (!files.write(file, data)) throw new IllegalStateException("写入配置文件失败 " + file);
    }
}
