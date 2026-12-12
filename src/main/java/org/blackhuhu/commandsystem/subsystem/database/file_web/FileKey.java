package org.blackhuhu.commandsystem.subsystem.database.file_web;

import java.util.ArrayDeque;
import java.util.regex.Pattern;

/** 只拼接逻辑键。文件身份、实际包根和访问权限由数据库来源决定。 */
final class FileKey {
    private static final Pattern ARCHIVE = Pattern.compile("(?i)\\.zip/");

    private FileKey() {}

    static String normalize(String key) {
        int split = key.indexOf(':');
        if (split <= 0 || key.substring(0, split).isBlank() || key.substring(split + 1).isBlank()) {
            throw new IllegalArgumentException("文件键应为 注册键:内部键 " + key);
        }
        // 内部资源命名空间和归档边界不参与相对路径的回退。
        int start = Math.max(key.lastIndexOf(':') + 1, key.lastIndexOf("!/") + 2);
        var archive = ARCHIVE.matcher(key);
        if (archive.find(start)) start = archive.end();
        String path = key.substring(start);
        if (key.charAt(split + 1) == '/' || path.startsWith("/") || key.indexOf('\\') >= 0 || key.indexOf('\0') >= 0) {
            throw new SecurityException("不安全的文件键 " + key);
        }
        var names = new ArrayDeque<String>();
        for (String name : path.split("/")) {
            if (name.isEmpty() || name.equals(".")) continue;
            if (name.equals("..")) {
                if (names.isEmpty()) throw new SecurityException("引用越出来源根 " + key);
                names.removeLast();
            } else {
                names.addLast(name);
            }
        }
        if (names.isEmpty()) throw new IllegalArgumentException("文件路径为空 " + key);
        return key.substring(0, start) + String.join("/", names);
    }

    static String resolve(String parent, String relative) {
        if (relative.isBlank() || relative.startsWith("/") || relative.contains(":") || relative.contains("!/")
                || ARCHIVE.matcher(relative).find()) {
            throw new SecurityException("文件引用必须使用相对路径 " + relative);
        }
        int start = Math.max(parent.lastIndexOf(':'), parent.lastIndexOf('/')) + 1;
        return normalize(parent.substring(0, start) + relative);
    }

    static String suffix(String path) {
        int dot = path.lastIndexOf('.');
        if (dot <= Math.max(path.lastIndexOf(':'), path.lastIndexOf('/')) || dot == path.length() - 1) {
            throw new IllegalArgumentException("未指定文件类型 " + path);
        }
        return path.substring(dot + 1);
    }
}
