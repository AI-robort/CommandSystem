package org.blackhuhu.commandsystem.subsystem.database.control_pack;

import com.google.common.hash.Hashing;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.blackhuhu.commandsystem.subsystem.database.command_system.CommandSystemFiles;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.NavigableSet;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;

import static org.blackhuhu.commandsystem.subsystem.database.command_system.CommandSystemFiles.relative;

/** 沿用控制包键和来源优先级。只检查清单位置，目录遍历和正文读取由具体烘焙方法发起。 */
final class PackSources {
    private static final String MANIFEST = "pack.json";
    private static final String RESOURCE_ROOT = "controlpacks/";
    private final Path root;
    private final CommandSystemFiles files;
    private final Supplier<? extends ResourceProvider> resources;

    PackSources(Path root, Supplier<? extends ResourceProvider> resources) {
        this.root = root.toAbsolutePath().normalize();
        this.files = new CommandSystemFiles(this.root);
        this.resources = Objects.requireNonNull(resources);
    }

    record Identity(String location, String prefix, Object origin) {
        /** 目录的 fileKey 只在本次运行中防替换。跨启动复核稳定路径、归档包根和内置资源提供者。 */
        String persistent() {
            String provider = origin instanceof String name ? name : "";
            return Hashing.sha256().hashUnencodedChars(location + '\0' + prefix + '\0' + provider).toString();
        }
    }

    /** 生命周期限定在一次工作线程访问内，缓存只保存 Identity，不持有流、ZIP 或资源管理器。 */
    interface Source extends AutoCloseable {
        Identity identity();
        List<String> files(String prefix) throws IOException;
        byte[] read(String path) throws IOException;
        @Override default void close() throws IOException {}
    }

    Set<String> packs() throws IOException {
        var names = new TreeSet<String>();
        if (resources.get() instanceof ResourceManager manager) {
            manager.listResources("controlpacks", id -> id.getPath().matches("controlpacks/[^/]+/pack\\.json"))
                    .keySet().forEach(id -> names.add("builtin." + id.getPath().split("/")[1]));
        }
        for (String group : List.of("builtin", "custom")) {
            Path folder = root.resolve(group);
            for (Path child : files.children(folder)) {
                String name = child.getFileName().toString();
                if (!relative(name)) continue;
                if (files.directory(child) && files.regular(child.resolve(MANIFEST))) {
                    names.add(group + "." + name);
                } else if (archiveName(name) && files.regular(child)) {
                    String key = group + "." + name.substring(0, name.length() - 4);
                    if (names.contains(key)) continue;
                    try (Source ignored = archive(child)) {
                        names.add(key);
                    } catch (IOException invalid) {
                        // 损坏或尚未复制完成的包不影响其他外观的枚举。
                    }
                }
            }
        }
        return Collections.unmodifiableSet(names);
    }

    Source open(String key) throws IOException {
        int dot = key.indexOf('.');
        String name = key.substring(dot + 1);
        if (!(key.startsWith("custom.") || key.startsWith("builtin.")) || !relative(name) || name.contains("/")) {
            throw new FileNotFoundException("控制包键无效 " + key);
        }
        if (key.startsWith("builtin.") && resources.get() instanceof ResourceManager manager) {
            String prefix = RESOURCE_ROOT + name + "/";
            var manifest = manager.listResources("controlpacks", id -> id.getPath().equals(prefix + MANIFEST));
            var id = manifest.keySet().stream().sorted().findFirst().orElse(null);
            if (id != null) {
                var entry = manifest.get(id);
                return new Builtin(new Identity(id.getNamespace(), prefix,
                        entry.source() == null ? null : entry.sourcePackId()), manager);
            }
        }
        Path group = root.resolve(key.substring(0, dot));
        if (files.directory(group)) {
            Path location = group.resolve(name);
            if (files.directory(location) && files.regular(location.resolve(MANIFEST))) {
                return new Directory(new Identity(location.toString(), "", files.directoryKey(location)), location, files);
            }
            for (Path file : files.children(group)) {
                String item = file.getFileName().toString();
                if (archiveName(item) && item.substring(0, item.length() - 4).equals(name) && files.regular(file)) {
                    return archive(file);
                }
            }
        }
        throw new FileNotFoundException("本端缺少控制包 " + key);
    }

    /** 与烘焙使用同一选包规则。只将本轮来源转为文件网身份，正文、import 与监听均交给文件网。 */
    String file(String pack, String relativePath) throws IOException {
        String name = path(relativePath);
        try (var source = open(pack)) {
            Identity identity = source.identity();
            String entry = identity.prefix() + name;
            if (source instanceof Directory directory) {
                Path file = directory.root().resolve(name);
                if (!files.regular(file)) throw new FileNotFoundException(name);
                return file.toString();
            }
            if (source instanceof Archive archive) {
                if (!archive.names().contains(entry)) throw new FileNotFoundException(name);
                return "zip:" + identity.location() + "!/" + entry;
            }
            var id = ResourceLocation.tryBuild(identity.location(), entry);
            if (id == null) throw new FileNotFoundException(name);
            return id.toString();
        }
    }

    static String path(String name) throws IOException {
        if (!relative(name)) throw new IOException("非法包内路径 " + name);
        return name;
    }

    static String prefix(String directory) throws IOException {
        if ("".equals(directory)) return "";
        if (directory != null && directory.endsWith("/")) directory = directory.substring(0, directory.length() - 1);
        return path(directory) + "/";
    }

    private static boolean archiveName(String name) {
        return name.length() > 4 && name.toLowerCase(Locale.ROOT).endsWith(".zip")
                && relative(name.substring(0, name.length() - 4));
    }

    private record Directory(Identity identity, Path root, CommandSystemFiles access) implements Source {
        @Override public List<String> files(String prefix) throws IOException {
            return List.copyOf(access.files(root, prefix));
        }

        @Override public byte[] read(String path) throws IOException {
            try {
                return access.read(root.resolve(PackSources.path(path)), CommandSystemFiles.SOURCE_LIMIT);
            } catch (NoSuchFileException missing) {
                throw new FileNotFoundException(path);
            }
        }
    }

    private Source archive(Path file) throws IOException {
        var zip = files.archive(file);
        try {
            String prefix = zip.prefix(MANIFEST);
            if (prefix == null) throw new FileNotFoundException("ZIP 缺少包清单 " + file);
            return new Archive(new Identity(file.toString(), prefix, null), zip, zip.names());
        } catch (IOException | RuntimeException failure) {
            zip.close();
            throw failure;
        }
    }

    private record Archive(Identity identity, CommandSystemFiles.Archive zip, NavigableSet<String> names) implements Source {
        @Override public List<String> files(String prefix) {
            String base = identity.prefix + prefix;
            return names.tailSet(base).stream().takeWhile(name -> name.startsWith(base))
                    .map(name -> name.substring(identity.prefix.length())).toList();
        }

        @Override public byte[] read(String path) throws IOException {
            String name = identity.prefix + path;
            if (!names.contains(name)) throw new FileNotFoundException(path);
            return zip.read(name);
        }

        @Override public void close() throws IOException { zip.close(); }
    }

    private record Builtin(Identity identity, ResourceManager manager) implements Source {
        @Override public List<String> files(String prefix) {
            String base = identity.prefix + prefix;
            return manager.listResources(base.substring(0, base.length() - 1), id ->
                            id.getNamespace().equals(identity.location) && id.getPath().startsWith(base))
                    .keySet().stream().map(id -> id.getPath().substring(identity.prefix.length()))
                    .filter(CommandSystemFiles::relative).sorted().toList();
        }

        @Override public byte[] read(String path) throws IOException {
            var id = ResourceLocation.tryBuild(identity.location, identity.prefix + path);
            if (id == null) throw new FileNotFoundException(path);
            return CommandSystemFiles.read(manager, id);
        }
    }
}
