package org.blackhuhu.commandsystem.database.file_web;

import net.minecraft.resources.ResourceLocation;
import org.blackhuhu.commandsystem.api.subsystem.control_pack.PackSource;
import org.blackhuhu.commandsystem.database.file.CommandSystemFiles;
import org.blackhuhu.commandsystem.subsystem.file_save.defaults.BuildFiles;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/** 控制包来源只由本端选版结果提供，作为缓存键的一部分。普通字符串不能指定本地包根。 */
record WebPath(String namespace, String path, PackSource origin) {
    static WebPath root(String address) {
        if (address == null) throw new IllegalArgumentException("缺少 root");
        if (address.startsWith("resource:")) {
            int colon = address.indexOf(':', "resource:".length());
            if (colon <= "resource:".length()) throw new IllegalArgumentException("缺少资源命名空间");
            return resolve(address.substring("resource:".length(), colon), "", address.substring(colon + 1), null);
        }
        String prefix = CommandSystemFiles.KEY + ":";
        return resolve("", "", address.startsWith(prefix) ? address.substring(prefix.length()) : address, null);
    }

    static WebPath inPack(PackSource source, String relative) {
        if (!BuildFiles.relativeFile(relative)) throw new IllegalArgumentException("无效控制包入口");
        return resolve("", "", relative, source);
    }

    String handle() { return namespace.isEmpty() ? CommandSystemFiles.KEY : "resource"; }
    String request() { return namespace.isEmpty() ? path : namespace + ":" + path; }
    boolean resource() {
        return origin == null ? !namespace.isEmpty() || path.equals("build.json")
                : origin.address(path).startsWith("resource:");
    }
    String address() {
        if (origin != null) return origin.address(path);
        return namespace.isEmpty() ? path : handle() + ":" + request();
    }

    String suffix() {
        int dot = path.lastIndexOf('.');
        return dot <= path.lastIndexOf('/') + 1 ? "" : path.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    WebPath relative(String reference) {
        String directory = path.substring(0, path.lastIndexOf('/') + 1);
        return resolve(namespace, directory, reference, origin);
    }

    /** 控制包可嵌套，最近的 build.json 所在目录才是实际包根。 */
    String pack(Predicate<ResourceLocation> exists) {
        if (namespace.isEmpty() || !path.startsWith("control_pack/")) return "";
        int first = path.indexOf('/', "control_pack/".length());
        if (first < 0) return path;
        for (int end = path.lastIndexOf('/'); end > first; end = path.lastIndexOf('/', end - 1)) {
            String folder = path.substring(0, end);
            if (exists.test(ResourceLocation.fromNamespaceAndPath(namespace, folder + "/build.json"))) return folder;
        }
        return path.substring(0, first);
    }

    private static WebPath resolve(String namespace, String base, String reference, PackSource origin) {
        if (reference == null || reference.isBlank() || reference.indexOf(':') >= 0
                || reference.indexOf('\\') >= 0 || reference.indexOf('\0') >= 0)
            throw new IllegalArgumentException("需要相对路径");
        var parts = new ArrayList<String>();
        if (!base.isEmpty()) parts.addAll(List.of(base.split("/")));
        for (String part : reference.split("/", -1)) {
            if (part.equals(".")) continue;
            if (part.equals("..")) {
                if (parts.isEmpty()) throw new IllegalArgumentException("路径越界");
                parts.removeLast();
            } else {
                if (part.isBlank() || !part.equals(part.strip())) throw new IllegalArgumentException("非法路径段");
                parts.add(part);
            }
        }
        if (reference.equals(".") || reference.endsWith("/.") || reference.equals("..") || reference.endsWith("/.."))
            throw new IllegalArgumentException("缺少文件名");
        String file = String.join("/", parts);
        if (origin != null) {
            if (!BuildFiles.relativeFile(file)) throw new IllegalArgumentException("无效控制包路径");
        } else if (namespace.isEmpty()) {
            if (!file.equals("build.json") && !BuildFiles.publicFile(file)) throw new IllegalArgumentException("无效公共路径");
        } else if (ResourceLocation.tryBuild(namespace, file) == null
                || !BuildFiles.relativeFile(namespace) || !BuildFiles.relativeFile(file)) {
            throw new IllegalArgumentException("无效资源路径");
        }
        return new WebPath(namespace, file, origin);
    }

    /** 所有节点都相对于本次入口的目录显示，查询时用同一基准还原。 */
    String describe(WebPath file) {
        String[] root = path.split("/");
        String[] target = file.path.split("/");
        int common = 0;
        while (common < root.length - 1 && common < target.length - 1 && root[common].equals(target[common])) common++;
        return "../".repeat(root.length - 1 - common) + String.join("/", List.of(target).subList(common, target.length));
    }
}
