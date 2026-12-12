package org.blackhuhu.commandsystem.subsystem.database.cache;

import com.google.common.hash.Hashing;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache.Artifact;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCache.Key;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType.Definition;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType.Entry;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType.Inputs;
import org.blackhuhu.commandsystem.api.database.cache.ResourceCacheType.SourceFiles;
import org.blackhuhu.commandsystem.subsystem.database.command_system.CommandSystemFiles;

import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** 文件任务的受限输入与可复核计划。源文件全程相对于同一个配置根，缓存输出永远不参与扫描。 */
final class CacheFiles implements SourceFiles, Inputs {
    private static final int MAX_INPUT = 16 << 20;
    private final Path root;
    private final CommandSystemFiles files;
    private final Map<String, String> observed = new LinkedHashMap<>();
    private final Map<Key, CacheBatch.Product> children = new LinkedHashMap<>();
    private Entry entry;

    CacheFiles(Path root) {
        this.root = root;
        this.files = new CommandSystemFiles(root);
    }

    static Set<String> list(Path root) throws IOException {
        return new CommandSystemFiles(root).files(root, "");
    }

    private byte[] read(String name) throws IOException {
        if (!CommandSystemFiles.relative(name)) throw new IOException("非法缓存输入 " + name);
        try {
            return files.read(root.resolve(name), MAX_INPUT);
        } catch (NoSuchFileException | FileNotFoundException missing) {
            return null;
        } catch (SecurityException denied) {
            throw new IOException("缓存输入越界 " + name, denied);
        }
    }

    private static String hash(byte[] bytes) {
        return bytes == null ? "missing" : Hashing.sha256().hashBytes(bytes).toString();
    }

    private byte[] observe(String name) throws IOException {
        byte[] bytes = read(name);
        String digest = hash(bytes);
        String previous = observed.putIfAbsent(name, digest);
        if (previous != null && !previous.equals(digest)) throw new IOException("烘焙期间输入已变更 " + name);
        return bytes;
    }

    @Override public InputStream open(String name) throws IOException {
        if (entry != null) throw new IOException("计划提交已经结束");
        return stream(name);
    }

    private InputStream stream(String name) throws IOException {
        byte[] bytes = observe(name);
        if (bytes == null) throw new FileNotFoundException(name);
        return new ByteArrayInputStream(bytes);
    }

    @Override public InputStream openFile(String name) throws IOException {
        if (!entry.entryFile().equals(name) && !entry.files().contains(name)) throw new IOException("未声明的文件 " + name);
        return stream(name);
    }

    @Override public Artifact dependency(Key key) throws IOException {
        var item = children.get(key);
        if (item == null) throw new IOException("未声明的依赖 " + key);
        return item.memo().artifact();
    }

    @Override public InputStream openDependency(Key key) throws IOException {
        Artifact artifact = dependency(key);
        return children.get(key).store().open(artifact).orElseThrow(() -> new IOException("缓存依赖已失效 " + key));
    }

    Entry plan(String path, ResourceCacheType task) throws IOException {
        if (observe(path) == null) throw new FileNotFoundException(path);
        var candidate = task.submit(path, this);
        if (!path.equals(candidate.entryFile()) || candidate.id().isBlank()) throw new IOException("非法缓存提交计划");
        entry = new Entry(candidate.id(), path, Set.copyOf(candidate.files()), Set.copyOf(candidate.dependencies()));
        for (String name : entry.files()) if (!observed.containsKey(name)) observe(name);
        return entry;
    }

    void include(Key key, CacheBatch.Product child) { children.put(key, child); }

    boolean valid() throws IOException {
        for (var file : observed.entrySet()) {
            if (!file.getValue().equals(hash(read(file.getKey())))) return false;
        }
        return true;
    }

    /** 目录文件名和类型名可能含点号，全部作为值保存。 */
    DataObject snapshot(DataObjectCodec codec) {
        var data = codec.builder().put("id", entry.id()).put("path", entry.entryFile())
                .put("files", observed.size()).put("dependencies", children.size());
        int i = 0;
        for (var file : observed.entrySet()) {
            data.put("f" + i++, codec.builder().put("name", file.getKey()).put("hash", file.getValue())
                    .put("declared", entry.files().contains(file.getKey())).build());
        }
        i = 0;
        for (var child : children.entrySet()) {
            Artifact ref = child.getValue().memo().artifact();
            data.put("d" + i++, codec.builder().put("type", child.getKey().type()).put("id", child.getKey().id())
                    .put("version", ref.format().formatVersion()).put("hash", ref.sha256()).put("size", ref.sizeBytes()).build());
        }
        return data.build();
    }

    Entry restore(String path, DataObject data, Map<Key, Artifact> expected) throws IOException {
        int files = data.getInt("files"), dependencies = data.getInt("dependencies");
        if (files < 1 || dependencies < 0 || (long) files + dependencies + 4 != data.values().size()
                || !path.equals(data.getString("path")) || data.getString("id").isBlank()) throw new IOException("缓存计划错误");
        var declared = new LinkedHashSet<String>();
        for (int i = 0; i < files; i++) {
            var file = data.getObject("f" + i);
            String name = file.getString("name");
            if (observed.put(name, file.getString("hash")) != null) throw new IOException("缓存输入重复");
            if (file.getBoolean("declared")) declared.add(name);
        }
        if (!observed.containsKey(path) || !valid()) return null;
        for (int i = 0; i < dependencies; i++) {
            var dep = data.getObject("d" + i);
            var key = new Key(dep.getString("type"), dep.getString("id"));
            var format = new Definition(key.type(), dep.getInt("version"));
            if (expected.put(key, new Artifact(format, dep.getString("hash"), dep.getLong("size"))) != null) {
                throw new IOException("缓存依赖重复");
            }
        }
        return entry = new Entry(data.getString("id"), path, Set.copyOf(declared), Set.copyOf(expected.keySet()));
    }
}
