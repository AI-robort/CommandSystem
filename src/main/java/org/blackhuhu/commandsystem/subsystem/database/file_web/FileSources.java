package org.blackhuhu.commandsystem.subsystem.database.file_web;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceProvider;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.zip.ZipFile;

/** 磁盘、ZIP 和本端资源管理器共用一套文件身份。磁盘路径以运行时指定的目录为根。 */
final class FileSources {
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final Pattern ZIP_PATH = Pattern.compile("\\.zip/", Pattern.CASE_INSENSITIVE);
    private final Path root;
    private final Supplier<ResourceProvider> resources;

    FileSources(Path root, Supplier<ResourceProvider> resources) {
        this.root = real(root.toAbsolutePath().normalize());
        this.resources = Objects.requireNonNull(resources);
    }

    String normalize(String path) {
        String name = checked(path);
        if (name.startsWith("zip:")) {
            int split = name.indexOf("!/");
            if (split <= 4) throw new IllegalArgumentException("ZIP 路径应为 zip:归档路径!/文件路径");
            return archive(disk(checked(name.substring(4, split))), name.substring(split + 2));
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
            Path file = disk(name.substring(0, zip.end() - 1));
            if (!Files.isDirectory(file)) return archive(file, name.substring(zip.end()));
        }
        return disk(name).toString();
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
            if (!zip && parent.startsWith("controlpacks/", start)) {
                int end = parent.indexOf('/', start + "controlpacks/".length());
                if (end >= 0 && !result.startsWith(parent.substring(0, end + 1))) {
                    throw new SecurityException("import 越出资源包 " + child);
                }
            }
            return result;
        }
        Path file = Path.of(parent);
        String result = normalize(file.resolveSibling(relative).toString());
        if (!watchedFile(result).startsWith(scope(file))) throw new SecurityException("import 越出包根 " + child);
        return result;
    }

    /** 资源更新由本端资源重载通知，归档内的所有节点共用外层文件的监听。 */
    static Path watchedFile(String canonical) {
        if (canonical.startsWith("zip:")) return Path.of(canonical.substring(4, canonical.indexOf("!/")));
        return isResource(canonical) ? null : Path.of(canonical);
    }

    byte[] read(String canonical) throws IOException {
        Path file = watchedFile(canonical);
        if (file == null) {
            ResourceProvider provider = resources.get();
            if (provider == null) throw new IOException("本端资源管理器尚未就绪");
            return limited(provider.open(ResourceLocation.parse(canonical)), canonical);
        }
        // 已发布的路径也要复查，防止热更新期间被替换成指向别处的链接。
        checkVisible(file);
        if (!file.equals(file.toRealPath())) {
            throw new SecurityException("文件已越界或身份发生变化 " + file);
        }
        if (!Files.isRegularFile(file)) throw new FileNotFoundException(canonical);
        if (!canonical.startsWith("zip:")) return limited(Files.newInputStream(file), canonical);
        try (var zip = new ZipFile(file.toFile())) {
            var entry = zip.getEntry(canonical.substring(canonical.indexOf("!/") + 2));
            if (entry == null || entry.isDirectory()) throw new FileNotFoundException(canonical);
            return limited(zip.getInputStream(entry), canonical);
        }
    }

    private static byte[] limited(InputStream stream, String name) throws IOException {
        try (stream) {
            byte[] data = stream.readNBytes(MAX_BYTES + 1);
            if (data.length > MAX_BYTES) throw new IOException("文件超过 4 MiB " + name);
            return data;
        }
    }

    private Path disk(String name) {
        Path path = root.resolve(name).normalize();
        checkVisible(path);
        Path actual = real(path);
        checkVisible(actual);
        if (!scope(path).equals(scope(actual))) throw new SecurityException("文件别名越出所属包根 " + name);
        return actual;
    }

    // 旧版私有目录仍可能包含账号数据，不能作为普通文件来源。
    private void checkVisible(Path path) {
        if (!path.startsWith(root) || !path.equals(path.normalize())
                || !path.equals(root) && path.getName(root.getNameCount()).toString().equalsIgnoreCase("cache")) {
            throw new SecurityException("文件越出可读范围 " + path);
        }
    }

    private Path scope(Path path) {
        Path local = root.relativize(path);
        if (local.getNameCount() < 2) return root;
        String group = local.getName(0).toString();
        return group.equalsIgnoreCase("builtin") || group.equalsIgnoreCase("custom")
                ? root.resolve(local.subpath(0, 2)) : root;
    }

    /** 文件删除后仍可按原路径查询节点。解析最近的现存祖先，避免链接绕过根目录检查。 */
    private static Path real(Path path) {
        Path existing = path;
        while (existing != null && !Files.exists(existing, LinkOption.NOFOLLOW_LINKS)) existing = existing.getParent();
        if (existing == null) throw new IllegalArgumentException("文件系统根不存在 " + path);
        try {
            return existing.toRealPath().resolve(existing.relativize(path));
        } catch (IOException failure) {
            throw new IllegalArgumentException("无法解析文件真实路径 " + path, failure);
        }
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
