package org.blackhuhu.commandsystem.subsystem.file_save.defaults;

import net.minecraft.resources.ResourceLocation;
import org.blackhuhu.commandsystem.api.database.file.BuildReader;
import org.blackhuhu.commandsystem.api.database.file.DataFileReader;
import org.blackhuhu.commandsystem.api.subsystem.file_save.ConfigWriter;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.data.ValueContainer;
import org.blackhuhu.commandsystem.database.file.CommandSystemFiles;
import org.blackhuhu.commandsystem.database.file.DefaultBuild;
import org.blackhuhu.commandsystem.database.file.build;
import org.blackhuhu.commandsystem.database.handle.IssuedHandle;
import org.blackhuhu.commandsystem.register_list.FileModuleRegister;
import org.blackhuhu.commandsystem.util.Side;
import org.jetbrains.annotations.ApiStatus;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 每次 Config 回调独享入口。根清单和内置控制包只使用资源声明，custom 不接受默认写入。 */
@ApiStatus.Internal
public final class BuildWriter implements ConfigWriter, AutoCloseable {
    private static final System.Logger LOG = System.getLogger(BuildWriter.class.getName());
    private static final String MANIFEST = "build.json";
    private final Side side;
    private final Path root;
    private final DataFileReader files;
    private final BuildResources resources;
    private final List<String> module;
    private final BuildReader builds;
    private final Thread owner = Thread.currentThread();
    private DataObject section;
    private boolean closed;

    public BuildWriter(Side side, Path root, DataFileReader files, BuildResources resources, List<String> module,
                       BuildReader builds) {
        this.side = side;
        this.root = root;
        this.files = files;
        this.resources = resources;
        this.module = List.copyOf(module);
        this.builds = builds;
    }

    @Override public void close() { closed = true; }

    private void checkActive() {
        if (closed || owner != Thread.currentThread()) throw new IllegalStateException("写入器仅在本次 Config 回调内可用");
    }

    @Override public Side side() {
        checkActive();
        return side;
    }

    private DataObject section() {
        if (section == null) section = builds.manifest();
        return section;
    }

    @Override public DataObject get(String key) {
        checkActive();
        if (key == null || key.isBlank()) return IssuedHandle.error("KEY_NOT_FOUND");
        var manifest = section();
        if (IssuedHandle.failed(manifest)) return manifest;
        var value = manifest.get(key);
        if (value.isEmpty()) return IssuedHandle.error("KEY_NOT_FOUND");
        try {
            // 回调退出即关闭写入头。只等待不依赖主线程回调的静态读取，异常模块不能永久卡住启动。
            return builds.read(text(value.get())).toCompletableFuture().get(5, TimeUnit.SECONDS);
        } catch (IllegalArgumentException invalid) {
            return IssuedHandle.error("INVALID_REFERENCE");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return IssuedHandle.error("INTERRUPTED");
        } catch (TimeoutException timeout) {
            return IssuedHandle.error("READ_TIMEOUT");
        } catch (ExecutionException failed) {
            warn(key, failed);
            return IssuedHandle.error("READ_FAILED");
        }
    }

    @Override public Map<ResourceLocation, DataObject> manifests(String folder) {
        checkActive();
        // DataObject 允许原地 put，不能把后续选版依赖的原始清单交给其他注册项。
        var result = new LinkedHashMap<ResourceLocation, DataObject>();
        resources.manifests(folder).forEach((id, data) -> result.put(id, data.copy()));
        if (DefaultBuild.RESOURCE.getPath().equals(folder + "/" + MANIFEST))
            result.put(DefaultBuild.RESOURCE, section().copy());
        return Collections.unmodifiableMap(result);
    }

    @Override public List<String> localFolders(String folder) {
        checkActive();
        var parent = new BuildFiles(root, folder);
        var names = new ArrayList<String>();
        try {
            if (parent.exists()) {
                try (var entries = Files.list(parent.directory())) {
                    for (var path : entries.sorted().toList()) {
                        String name = path.getFileName().toString();
                        attempt(path.toString(), () -> {
                            var child = new BuildFiles(root, folder.isEmpty() ? name : folder + "/" + name);
                            if (child.existing(MANIFEST) != null) names.add(name);
                        });
                    }
                }
            }
        } catch (IOException | RuntimeException error) {
            warn(folder, error);
        }
        return List.copyOf(names);
    }

    @Override public void build(String directory, ResourceLocation template) {
        checkActive();
        String path = directory.isEmpty() ? MANIFEST : directory + "/" + MANIFEST;
        attempt(path + " (" + template + ")", () -> {
            if (directory.isEmpty()) {
                if (!module.equals(FileModuleRegister.path(CommandSystemFiles.KEY)) || !DefaultBuild.RESOURCE.equals(template))
                    throw new IllegalArgumentException("只有 command_system 可以按固定根清单准备公共目录");
                apply(new BuildFiles(root, ""), path, section());
                return;
            }
            if (DefaultBuild.RESOURCE.equals(template)) throw new IllegalArgumentException("禁止复制资源根清单");
            String[] parts = directory.split("/", -1);
            if (parts[0].equalsIgnoreCase(build.CONTROL_PACK.directory()))
                throw new IllegalArgumentException("custom 控制包不接受默认文件写入");
            var targets = new BuildFiles(root, directory);
            if (parts[0].equalsIgnoreCase(build.BUILTIN.directory())) {
                if (!module.equals(FileModuleRegister.path("control_pack")) || parts.length != 2 || template == null
                        || !template.getPath().startsWith("control_pack/") || !template.getPath().endsWith("/build.json"))
                    throw new IllegalArgumentException("内置控制包只能从本包资源导出");
                targets.copy(MANIFEST, () -> resources.template(template));
                exportBuiltin(targets, path, template);
                return;
            }
            if (template != null) targets.copy(MANIFEST, () -> resources.template(template));
            var local = targets.existing(MANIFEST);
            if (local == null) return;
            DataObject data = files.readIfPresent(local).orElseThrow();
            apply(targets, path, data);
        });
    }

    private void apply(BuildFiles files, String path, DataObject data) {
        data.get("directories").ifPresent(field -> attempt(path + " directories", () -> {
            List<?> entries = field.toJava(List.class);
            for (int i = 0; i < entries.size(); i++) {
                var entry = entries.get(i);
                attempt(path + " directories[" + i + "]", () -> files.mkdir(text((ValueContainer) entry)));
            }
        }));
        data.get("copy").ifPresent(field -> attempt(path + " copy", () -> {
            var entries = field.toJava(DataObject.class);
            entries.values().forEach((target, source) -> attempt(path + " copy[" + target + "]",
                    () -> files.copy(target, () -> resources.manager().open(address(text(source))))));
        }));
    }

    /** 只按资源包内的实际文件导出，不解析磁盘副本和控制包清单中的 copy。 */
    private void exportBuiltin(BuildFiles files, String path, ResourceLocation template) {
        String location = template.getPath();
        String folder = location.substring(0, location.lastIndexOf('/'));
        var entries = resources.listResources(folder, id -> id.getNamespace().equals(template.getNamespace())
                && !id.equals(template) && id.getPath().startsWith(folder + "/"));
        // 子目录中带有独立清单的包自行决定是否写盘，不能借父目录绕过 copyToLocal。
        var nested = entries.keySet().stream().map(ResourceLocation::getPath)
                .filter(name -> name.endsWith("/build.json"))
                .map(name -> name.substring(0, name.length() - MANIFEST.length())).toList();
        entries.forEach((id, resource) -> {
            if (nested.stream().anyMatch(id.getPath()::startsWith)) return;
            String relative = id.getPath().substring(folder.length() + 1);
            attempt(path + " " + id, () -> files.copy(relative, resource::open));
        });
    }

    private static String text(ValueContainer value) {
        if (!value.current().isNull() && value.toJava(Object.class) instanceof String text) return text;
        throw new IllegalArgumentException("需要字符串");
    }

    private static ResourceLocation address(String name) {
        String[] parts = name.split(":", 3);
        if (parts.length == 3 && parts[0].equals("resource") && BuildFiles.relativeFile(parts[1])
                && BuildFiles.relativeFile(parts[2])) {
            var id = ResourceLocation.tryBuild(parts[1], parts[2]);
            if (id != null && !DefaultBuild.RESOURCE.equals(id)) return id;
        }
        throw new IllegalArgumentException("无效的资源地址 " + name);
    }

    @FunctionalInterface
    private interface Action { void run() throws IOException; }

    private void attempt(String item, Action action) {
        try {
            action.run();
        } catch (IOException | RuntimeException error) {
            warn(item, error);
        }
    }

    private void warn(String item, Exception error) {
        LOG.log(System.Logger.Level.WARNING, "无法生成默认文件 " + module + " " + item + "，" + error);
    }
}
