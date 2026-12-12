package org.blackhuhu.commandsystem.subsystem.database.control_pack;

import com.google.common.hash.Hashing;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackBaker;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 每次方法调用独享的访问记录。只保留内容摘要、目录成员和依赖快照，不长期持有源文件正文。 */
final class PackInputs implements ControlPackBaker.Input {
    @FunctionalInterface
    interface Resolve {
        DataObject get(String key) throws IOException;
    }

    record Trace(Map<String, String> hashes, Map<String, List<String>> folders, Map<String, DataObject> data) {}

    /** 本轮复核只记每个路径的摘要或成员，读失败记为 null。提交前重新建立一份，不能跨轮复用。 */
    static final class Verification {
        private final PackSources.Source source;
        private final Map<String, String> hashes = new LinkedHashMap<>();
        private final Map<String, List<String>> folders = new LinkedHashMap<>();

        Verification(PackSources.Source source) { this.source = source; }

        boolean matches(Trace trace) {
            for (var file : trace.hashes.entrySet()) {
                String name = file.getKey();
                if (!hashes.containsKey(name)) {
                    try { hashes.put(name, hash(bytes(source, name))); }
                    catch (IOException unreadable) { hashes.put(name, null); }
                }
                if (!file.getValue().equals(hashes.get(name))) return false;
            }
            for (var folder : trace.folders.entrySet()) {
                String prefix = folder.getKey();
                if (!folders.containsKey(prefix)) {
                    try { folders.put(prefix, source.files(prefix)); }
                    catch (IOException unreadable) { folders.put(prefix, null); }
                }
                if (!folder.getValue().equals(folders.get(prefix))) return false;
            }
            return true;
        }
    }

    private final Thread owner = Thread.currentThread();
    private final Map<String, String> hashes = new LinkedHashMap<>();
    private final Map<String, List<String>> folders = new LinkedHashMap<>();
    private final Map<String, DataObject> data = new LinkedHashMap<>();
    private final Resolve resolve;
    private final PackSources.Source source;
    private boolean closed;
    private IOException failed;

    PackInputs(PackSources.Source source, Resolve resolve) {
        this.source = source;
        this.resolve = resolve;
    }

    private void check() throws IOException {
        if (Thread.currentThread() != owner || closed) throw new IOException("控制包烘焙输入已失效");
        if (failed != null) throw failed;
    }

    private static String hash(byte[] bytes) {
        return bytes == null ? "" : Hashing.sha256().hashBytes(bytes).toString();
    }

    private static byte[] bytes(PackSources.Source source, String name) throws IOException {
        try {
            return source.read(name);
        } catch (FileNotFoundException missing) {
            return null;
        }
    }

    @Override public List<String> files(String directory) throws IOException {
        check();
        String prefix = PackSources.prefix(directory);
        List<String> previous = folders.get(prefix);
        if (previous != null) return previous;
        try {
            List<String> names = source.files(prefix);
            folders.put(prefix, names);
            return names;
        } catch (IOException failure) {
            failed = failure;
            throw failure;
        }
    }

    @Override public byte[] readBytes(String relativePath) throws IOException {
        check();
        String name = PackSources.path(relativePath);
        byte[] value;
        try {
            value = bytes(source, name);
        } catch (IOException failure) {
            failed = failure;
            throw failure;
        }
        String hash = hash(value);
        String previous = hashes.putIfAbsent(name, hash);
        if (previous != null && !previous.equals(hash)) {
            failed = new IOException("同一批次内文件内容发生变化 " + name);
            throw failed;
        }
        if (value == null) throw new FileNotFoundException(name);
        return value;
    }

    @Override public String readText(String relativePath) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(readBytes(relativePath))).toString();
    }

    @Override public DataObject data(String key) throws IOException {
        check();
        DataObject result = data.get(key);
        if (result != null) return result;
        try {
            result = resolve.get(key);
            data.put(key, result);
            return result;
        } catch (IOException failure) {
            failed = failure;
            throw failure;
        }
    }

    Trace snapshot() throws IOException {
        check();
        return new Trace(Map.copyOf(hashes), Map.copyOf(folders), Map.copyOf(data));
    }

    void close() { closed = true; }
}
