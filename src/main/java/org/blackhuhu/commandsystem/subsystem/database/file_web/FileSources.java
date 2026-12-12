package org.blackhuhu.commandsystem.subsystem.database.file_web;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.blackhuhu.commandsystem.subsystem.database.command_system.CommandSystemFiles;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** 磁盘、ZIP 和本端资源管理器共用一套文件身份。磁盘路径以运行时指定的目录为根。 */
final class FileSources {
    private static final Pattern ZIP_PATH = Pattern.compile("\\.zip/", Pattern.CASE_INSENSITIVE);
    private final Path root;
    private final CommandSystemFiles files;
    private final Supplier<ResourceProvider> resources;
    // 文件网在一次图锁内先读父文件，再解析其直接引用。仅保留该次读取的边界，不持有 ZIP。
    private record ZipParent(String path, String prefix) {}
    private ZipParent lastParent;

    FileSources(Path root, Supplier<ResourceProvider> resources) {
        this.root = CommandSystemFiles.identity(root.toAbsolutePath().normalize());
        this.files = new CommandSystemFiles(this.root);
        this.resources = Objects.requireNonNull(resources);
    }

    String normalize(String path) {
        String name = checked(path);
        if (name.startsWith("zip:")) {
            int split = name.indexOf("!/");
            if (split <= 4) throw new IllegalArgumentException("ZIP 路径应为 zip:归档路径!/文件路径");
            return archive(files.resolve(checked(name.substring(4, split))), name.substring(split + 2));
        }
        if (isResource(name)) {
            int colon = name.indexOf(':');
            String namespace = name.substring(0, colon).toLowerCase(Locale.ROOT);
            String inner = inner(name.substring(colon + 1)).toLowerCase(Locale.ROOT);
            var location = ResourceLocation.tryBuild(namespace, inner);
            if (location == null || namespace.isEmpty() || namespace.equals(".") || namespace.equals("..")) {
                throw new IllegalArgumentException("资源标识无效 " + path);
            }
            return location.toString();
        }
        // 先定位归档边界，再归一化内部路径，不能让 zip/../foo 退回磁盘。
        var zip = ZIP_PATH.matcher(name);
        while (zip.find()) {
            Path file = files.resolve(name.substring(0, zip.end() - 1));
            try {
                if (!files.directory(file)) return archive(file, name.substring(zip.end()));
            } catch (IOException failure) {
                throw new IllegalArgumentException("无法识别归档路径 " + file, failure);
            }
        }
        return files.resolve(name).toString();
    }

    /** 已规范化的父文件决定来源及包根，import 只能给出相对文件名。 */
    String resolve(String parent, String child) {
        String relative = checked(child);
        if (relative.startsWith("/") || relative.contains(":")) {
            throw new IllegalArgumentException("import 必须使用相对路径 " + child);
        }
        if (parent.startsWith("zip:") || isResource(parent)) {
            boolean zip = parent.startsWith("zip:");
            int start = zip ? parent.indexOf("!/") + 2 : parent.indexOf(':') + 1;
            int folder = Math.max(start, parent.lastIndexOf('/') + 1);
            String result = normalize(parent.substring(0, folder) + relative);
            if (zip) {
                // 只有跨首段目录的引用才可能越过单层包装目录。普通归档沿用原来的根。
                int end = parent.indexOf('/', start);
                if (end >= 0 && !result.startsWith(parent.substring(0, end + 1))) {
                    String prefix = zipRoot(parent);
                    if (!result.startsWith(prefix)) throw new SecurityException("import 越出 ZIP 控制包 " + child);
                }
            } else if (parent.startsWith("controlpacks/", start)) {
                int end = parent.indexOf('/', start + "controlpacks/".length());
                if (end >= 0 && !result.startsWith(parent.substring(0, end + 1))) {
                    throw new SecurityException("import 越出资源包 " + child);
                }
            }
            return result;
        }
        Path file = Path.of(parent);
        String result = normalize(file.resolveSibling(relative).toString());
        Path local = root.relativize(file);
        if (local.getNameCount() >= 3 && (local.startsWith("custom") || local.startsWith("builtin"))) {
            Path pack = root.resolve(local.subpath(0, 2));
            if (!watchedFile(result).startsWith(pack)) throw new SecurityException("import 越出控制包 " + child);
        }
        return result;
    }

    /** 资源更新由本端资源重载通知，归档内的所有节点共用外层文件的监听。 */
    static Path watchedFile(String canonical) {
        if (canonical.startsWith("zip:")) return Path.of(canonical.substring(4, canonical.indexOf("!/")));
        return isResource(canonical) ? null : Path.of(canonical);
    }

    byte[] read(String canonical) throws IOException {
        lastParent = null;
        Path file = watchedFile(canonical);
        if (file == null) return CommandSystemFiles.read(resources.get(), ResourceLocation.parse(canonical));
        if (!canonical.startsWith("zip:")) return files.read(file, CommandSystemFiles.SOURCE_LIMIT);
        try (var zip = files.archive(file)) {
            String name = canonical.substring(canonical.indexOf("!/") + 2);
            byte[] data = zip.read(name);
            lastParent = new ZipParent(canonical, zipRoot(canonical, file, zip));
            return data;
        }
    }

    private String zipRoot(String parent) {
        if (lastParent != null && lastParent.path().equals(parent)) return lastParent.prefix();
        Path file = watchedFile(parent);
        try (var zip = files.archive(file)) {
            return zipRoot(parent, file, zip);
        } catch (IOException failure) {
            throw new IllegalArgumentException("无法确认 ZIP 包根 " + file, failure);
        }
    }

    private String zipRoot(String parent, Path file, CommandSystemFiles.Archive zip) throws IOException {
        String base = parent.substring(0, parent.indexOf("!/") + 2);
        Path local = root.relativize(file);
        if (local.getNameCount() == 2 && (local.startsWith("custom") || local.startsWith("builtin"))
                && file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip")) {
            String prefix = zip.prefix("pack.json");
            if (prefix != null && parent.startsWith(base + prefix)) return base + prefix;
        }
        return base;
    }

    private static String archive(Path file, String entry) {
        return "zip:" + file + "!/" + inner(entry);
    }

    private static boolean isResource(String name) {
        int colon = name.indexOf(':');
        // Windows 盘符与命名空间都带冒号。
        return colon >= 0 && !(colon == 1 && name.length() > 2
                && (name.charAt(2) == '/' || name.charAt(2) == '\\') && Character.isLetter(name.charAt(0)));
    }

    private static String checked(String name) {
        if (name == null || name.isBlank() || name.indexOf('\0') >= 0 || name.startsWith("@/")) {
            throw new IllegalArgumentException("文件路径无效 " + name);
        }
        return name.replace('\\', '/');
    }

    private static String inner(String path) {
        if (path.isBlank() || path.startsWith("/") || path.contains(":")) {
            throw new IllegalArgumentException("包内路径无效 " + path);
        }
        var parts = new ArrayDeque<String>();
        for (String part : path.split("/")) {
            if (part.isEmpty() || part.equals(".")) continue;
            if (part.equals("..")) {
                if (parts.isEmpty()) throw new SecurityException("文件越出包根 " + path);
                parts.removeLast();
            } else {
                parts.addLast(part);
            }
        }
        if (parts.isEmpty()) throw new IllegalArgumentException("包内路径缺少文件名 " + path);
        return String.join("/", parts);
    }
}
