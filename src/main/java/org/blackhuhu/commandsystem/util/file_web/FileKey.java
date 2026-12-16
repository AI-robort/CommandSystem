package org.blackhuhu.commandsystem.util.file_web;

import org.blackhuhu.commandsystem.api.sub_system.control_pack.ControlPack;
import org.blackhuhu.commandsystem.auto_register.common.CommonFiles;
import org.blackhuhu.commandsystem.auto_register.components.ComponentsFiles;
import org.blackhuhu.commandsystem.auto_register.shared.SharedFiles;
import org.blackhuhu.commandsystem.subsystem.database.file_source.GameResources;

import java.util.ArrayDeque;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** 解析文件键并逐条检查 import。文件来源只负责定位和读取本次绑定的文件。 */
public final class FileKey {
    private static final Pattern ARCHIVE = Pattern.compile("(?i)\\.zip/");

    private static final Set<String> SHARED = Set.of(SharedFiles.KEY, CommonFiles.KEY, ComponentsFiles.KEY);

    private FileKey() {}

    public static String normalize(String key) {
        if (preview(key)) {
            int split = key.indexOf('/');
            if (split < 0) throw new IllegalArgumentException("预览键缺少文件");
            org.blackhuhu.commandsystem.subsystem.database.file_source.PackIndex.validate(key.substring(split + 1), true);
            return key;
        }
        int split = key.indexOf(':');
        if (split <= 0 || key.substring(0, split).isBlank() || key.substring(split + 1).isBlank()) {
            throw new IllegalArgumentException("文件键应为 注册键:内部键 " + key);
        }
        String source = key.substring(0, split);
        String internal = key.substring(split + 1);
        if (GameResources.source(source)) {
            int colon = internal.indexOf(':');
            if (colon <= 0 || colon != internal.lastIndexOf(':') || internal.contains("!/") || ARCHIVE.matcher(internal).find())
                throw new IllegalArgumentException("资源键应为 来源:模组ID:路径 " + key);
        } else if (ControlPack.KEY.equals(source) && internal.contains(":")) {
            throw new SecurityException("磁盘根不接受嵌套来源 " + key);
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
        String normalized = key.substring(0, start) + String.join("/", names);
        if (GameResources.source(source)) GameResources.location(normalized.substring(split + 1));
        return normalized;
    }

    static boolean preview(String key) { return key.startsWith("controlPackPreview:"); }
    static boolean resource(String key) { return GameResources.source(key.substring(0, key.indexOf(':'))); }

    static boolean pack(String key) { return key.startsWith(ControlPack.KEY + ":"); }

    private static boolean sharedAsset(String key) {
        int start = key.lastIndexOf(':') + 1;
        return key.startsWith(GameResources.SHARED, start) || key.startsWith(GameResources.PUBLIC, start);
    }

    /** 显式来源从对应根开始，未写前缀时继承当前文件。每一跳都检查归一化后的目标。 */
    public static String resolve(String entry, String parent, String reference, Predicate<String> diskSource) {
        if (reference.isBlank() || reference.startsWith("/") || reference.contains("!/")
                || ARCHIVE.matcher(reference).find()) throw new SecurityException("非法文件引用 " + reference);
        String origin = parent.substring(0, parent.indexOf(':'));
        if (preview(parent)) {
            if (reference.contains(":")) throw new SecurityException("预览禁止跨来源");
            int split = parent.indexOf('/') + 1;
            return normalize(parent.substring(0, split) + normalize("preview:" +
                    parent.substring(split, parent.lastIndexOf('/') + 1) + reference).substring(8));
        }
        int colon = reference.indexOf(':');
        String target;
        if (colon < 0) {
            int start = Math.max(parent.lastIndexOf(':'), parent.lastIndexOf('/')) + 1;
            target = normalize(parent.substring(0, start) + reference);
        } else {
            String source = reference.substring(0, colon);
            if (!known(origin, diskSource) || !known(source, diskSource))
                throw new SecurityException("不支持跨来源引用 " + reference);
            target = normalize(reference);
        }

        String source = target.substring(0, target.indexOf(':'));
        boolean restricted = pack(entry) || pack(parent) || SHARED.contains(origin)
                || GameResources.source(origin) && sharedAsset(parent);
        if (diskSource.test(source) && (restricted || GameResources.source(origin)) && !SHARED.contains(source)) {
            throw new SecurityException("该来源未开放共享 " + target);
        }
        if (GameResources.source(source) && restricted && !sharedAsset(target)) {
            throw new SecurityException("控制包只能引用 control_pack/shared/ 下的公共资源 " + target);
        }
        return target;
    }

    private static boolean known(String source, Predicate<String> diskSource) {
        return diskSource.test(source) || source.equals(ControlPack.KEY) || GameResources.source(source);
    }

    static String suffix(String path) {
        int dot = path.lastIndexOf('.');
        if (dot <= Math.max(path.lastIndexOf(':'), path.lastIndexOf('/')) || dot == path.length() - 1) {
            if (resource(path)) return "";
            throw new IllegalArgumentException("未指定文件类型 " + path);
        }
        return path.substring(dot + 1);
    }
}
