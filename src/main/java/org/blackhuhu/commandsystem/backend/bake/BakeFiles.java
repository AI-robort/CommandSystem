package org.blackhuhu.commandsystem.backend.bake;

import com.google.common.hash.HashCode;
import com.google.common.hash.Hashing;
import com.google.common.io.MoreFiles;
import org.blackhuhu.commandsystem.api.database.cache.BakeFunction;
import org.blackhuhu.commandsystem.api.database.cache.BakePort;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.DirtyMarkTransfer;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.file_watch.FileWatchService;
import org.blackhuhu.commandsystem.database.file.build;
import org.blackhuhu.commandsystem.database.registry.SharedChanges;
import org.blackhuhu.commandsystem.subsystem.file_save.defaults.BuildFiles;
import org.blackhuhu.commandsystem.util.data_object.codec.SnapshotCodec;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

/** 所属队列串行管理声明。公共文件监听只负责唤醒，不在监听线程读写成品或执行业务。 */
final class BakeFiles {
    private record Key(List<String> path, String method, Path product) {}
    private record Input(Path file, HashCode content) {}
    private record Version(List<Input> inputs, HashCode product) {
        boolean missing() { return inputs.stream().anyMatch(input -> input.content == null); }
    }

    // 单人游戏两个端可能共用同一份文件。只在该文件上互斥，并以真实内容确认本框架的写入。
    private static final class Target {
        // 键为每份仍有效的依赖声明。两端登记相同目标时，关闭任一端只撤销自己的引用。
        final Map<List<Path>, Integer> dependencies = new HashMap<>();
        Version published;
    }

    private static final Map<Path, Target> targets = new HashMap<>();

    private static synchronized Target retainTarget(Path product, List<Path> inputs) {
        // 成品也可以作为另一项的来源。沿现有依赖逐层检查，避免两项相互写回触发无限烘焙。
        var pending = new ArrayDeque<>(inputs);
        var visited = new HashSet<Path>();
        while (!pending.isEmpty()) {
            var path = pending.removeFirst();
            if (path.equals(product)) throw new IllegalArgumentException("烘焙文件存在循环依赖 " + product);
            if (!visited.add(path)) continue;
            var dependency = targets.get(path);
            if (dependency != null) dependency.dependencies.keySet().forEach(pending::addAll);
        }
        var target = targets.computeIfAbsent(product, ignored -> new Target());
        target.dependencies.merge(inputs, 1, Integer::sum);
        return target;
    }

    private static synchronized void releaseTarget(Path product, Target target, List<Path> inputs) {
        target.dependencies.computeIfPresent(inputs, (key, count) -> count == 1 ? null : count - 1);
        if (target.dependencies.isEmpty()) targets.remove(product, target);
    }

    private final Map<Key, Binding> bindings = new LinkedHashMap<>();
    private record Cached(String version, Version files, byte[] result) {}
    // 临时提交只缓存内容快照，不保留生成函数、账号视图或 Java 引用。
    private final LinkedHashMap<Path, Cached> recent = new LinkedHashMap<>(16, .75f, true);
    private final BakeQueue queue;
    private final Supplier<FileWatchService> watcher;
    private final Supplier<Path> config;

    BakeFiles(BakeQueue queue, Supplier<FileWatchService> watcher, Supplier<Path> config) {
        this.queue = queue;
        this.watcher = watcher;
        this.config = config;
    }

    boolean matches(List<String> path, String method, String request, BakeFunction function) {
        if (!BuildFiles.relativeFile(request)) return false;
        var base = config.get();
        var output = build.BAKE.resolve(base).resolve(request);
        var source = build.ROOT.resolve(base).resolve(request);
        if (bindings.containsKey(new Key(path, method, output))) return true;
        for (var binding : bindings.values()) {
            if (binding.key.path.equals(path) && binding.key.method.equals(method) && binding.sources.contains(source))
                return true;
        }
        return function.getTarget().map(target -> output.equals(target.toAbsolutePath().normalize())).orElse(false)
                || function.getSources().stream().anyMatch(file -> source.equals(file.toAbsolutePath().normalize()));
    }

    void submit(BakeRequest file, BakeFunction generate, BakePort port) {
        var declared = generate.getTarget();
        if (file == null && declared.isEmpty()) {
            generate.bake(port);
            return;
        }
        dynamic(file, declared.orElse(null), generate.getSources(), generate::isValid, port, p -> {
            generate.bake(p);
            return null;
        }, false);
    }

    DataObject submitAsync(BakeRequest file, Function<BakePort, DataObject> generate, BakePort port) {
        return dynamic(file, null, List.of(), () -> true, port, generate, true);
    }

    private DataObject dynamic(BakeRequest file, Path declared, List<Path> sources, BooleanSupplier valid,
                               BakePort port, Function<BakePort, DataObject> generate, boolean hasResult) {
        Path root = build.BAKE.resolve(config.get());
        if (file != null && !BuildFiles.relativeFile(file.request())) throw new IllegalArgumentException("无效烘焙引用");
        Path output = file != null ? root.resolve(file.request()) : declared.toAbsolutePath().normalize();
        if (!output.startsWith(root) || output.equals(root)
                || declared != null && !output.equals(declared.toAbsolutePath().normalize()))
            throw new IllegalArgumentException("成品与本端烘焙引用不一致");
        var inputs = sources.stream().map(p -> p.toAbsolutePath().normalize()).distinct().sorted().toList();
        String version = file == null ? null : file.version();
        try {
            checkTarget(root, output);
            var binding = new Binding(new Key(List.of(), "", output), null, inputs, root);
            try {
                synchronized (binding.target) {
                    var before = binding.read();
                    if (before.missing()) throw new NoSuchFileException("缺少烘焙来源");
                    var last = recent.get(output);
                    boolean same = last != null && last.files.equals(before) && Objects.equals(version, last.version);
                    if (same && hasResult && last.result != null) return SnapshotCodec.decode(last.result);
                    if (!hasResult && before.product != null && (same || last == null && version == null
                            && !binding.newerSource()) && valid.getAsBoolean()) return null;
                    DataObject[] answer = new DataObject[1];
                    binding.generate(port, p -> {
                        answer[0] = generate.apply(p);
                        if (hasResult) Objects.requireNonNull(answer[0], "烘焙函数返回 null");
                    }, valid, before, !hasResult || before.product != null);
                    if (binding.dirty.isDirty()) throw new IOException("生成期间烘焙来源已变化");
                    var after = binding.observed;
                    if (hasResult && answer[0].get("errorCode").isPresent()) {
                        recent.remove(output);
                    } else if (after.product != null || hasResult && version != null) {
                        byte[] bytes = hasResult ? SnapshotCodec.encode(answer[0]) : null;
                        recent.put(output, new Cached(version, after, bytes));
                        if (recent.size() > 128) recent.pollFirstEntry();
                    } else recent.remove(output);
                    return answer[0];
                }
            } finally {
                binding.retire();
            }
        } catch (IOException failure) {
            throw new UncheckedIOException("动态烘焙失败 " + output, failure);
        }
    }

    void watch(List<String> path, String method, Set<Path> declared, SharedChanges owner, List<Path> sources,
               Path product, BooleanSupplier valid, BakeFunction generate) {
        Objects.requireNonNull(valid);
        Objects.requireNonNull(generate);
        Path output = product.toAbsolutePath().normalize();
        Path root = build.BAKE.resolve(config.get());
        if (!output.startsWith(root) || output.equals(root)) throw new IllegalArgumentException("烘焙目标必须在 cache 内 " + output);
        var paths = new LinkedHashSet<Path>();
        for (Path dependency : sources) paths.add(dependency.toAbsolutePath().normalize());
        if (!declared.add(output)) throw new IllegalArgumentException("同一入口重复声明成品 " + output);
        var key = new Key(path, method, output);
        var inputs = paths.stream().sorted().toList();
        var binding = bindings.get(key);
        try {
            checkTarget(root, output);
            if (binding == null || !binding.sources.equals(inputs)) {
                var next = new Binding(key, owner, inputs, root);
                bindings.put(key, next);
                if (binding != null) {
                    // 依赖集合本身变了。即便新依赖的时间戳更早，也要重新生成。
                    next.dirty.markDirty();
                    binding.retire();
                }
                binding = next;
            }
            binding.check(valid, generate);
        } catch (IOException failure) {
            throw new UncheckedIOException("检查烘焙依赖失败 " + output, failure);
        }
    }

    void retain(List<String> path, String method, Set<Path> declared) {
        bindings.entrySet().removeIf(entry -> {
            Key key = entry.getKey();
            if (!key.path.equals(path) || !key.method.equals(method) || declared.contains(key.product)) return false;
            entry.getValue().retire();
            return true;
        });
    }

    synchronized void close() {
        bindings.values().forEach(Binding::retire);
        bindings.clear();
        recent.clear();
    }

    private static void checkTarget(Path root, Path target) throws IOException {
        for (Path cursor = target; cursor != null; cursor = cursor.getParent()) {
            try {
                var attrs = Files.readAttributes(cursor, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (attrs.isSymbolicLink() || attrs.isOther() || (cursor.equals(target) ? !attrs.isRegularFile() : !attrs.isDirectory()))
                    throw new IOException("烘焙路径含链接或类型错误 " + cursor);
            } catch (NoSuchFileException missing) {
                // 缺失的目录只在真正生成时创建。
            }
            if (cursor.equals(root.getParent().getParent())) break;
        }
    }

    private static HashCode content(Path file) throws IOException {
        try {
            return MoreFiles.asByteSource(file).hash(Hashing.sha256());
        } catch (NoSuchFileException missing) {
            return null;
        }
    }

    private final class Binding {
        final Key key;
        final SharedChanges owner;
        final List<Path> sources;
        final Path root;
        final Target target;
        final DirtyMarkTransfer dirty = new DirtyMarkTransfer();
        final DirtyMarkTransfer event = new DirtyMarkTransfer(this::schedule);
        volatile boolean retired;
        Version observed;
        CompletableFuture<Void> queued;

        Binding(Key key, SharedChanges owner, List<Path> sources, Path root) throws IOException {
            this.key = key;
            this.owner = owner;
            this.sources = sources;
            this.root = root;
            target = retainTarget(key.product, sources);
            if (owner == null) return;
            try {
                var service = watcher.get();
                for (var path : sources) service.watch(path, event);
                service.watch(key.product, event);
            } catch (IOException | RuntimeException failure) {
                retire();
                throw failure;
            }
        }

        void retire() {
            retired = true;
            releaseTarget(key.product, target, sources);
            // 不调用 unwatch(path)，否则会把其他存储和读取桥的监听一起撤掉。
        }

        void schedule() {
            if (retired || owner == null) return;
            try {
                queue.signal(ignored -> {
                    if (retired || bindings.get(key) != this || !event.markClean()) return;
                    try {
                        if (observe()) queue.recheck(key.path, key.method);
                    } catch (IOException failure) {
                        dirty.markDirty();
                        owner.markDirty();
                        throw new UncheckedIOException("检查烘焙文件变化失败 " + key.product, failure);
                    }
                });
            } catch (RejectedExecutionException closing) {
                // 管理器先停止受理生成函数，再释放本端的监听引用。
            }
        }

        Version read() throws IOException {
            checkTarget(root, key.product);
            var inputs = new ArrayList<Input>(sources.size());
            for (var path : sources) inputs.add(new Input(path, content(path)));
            return new Version(List.copyOf(inputs), content(key.product));
        }

        boolean newerSource() throws IOException {
            var written = Files.getLastModifiedTime(key.product);
            for (var source : sources)
                if (Files.getLastModifiedTime(source).compareTo(written) > 0) return true;
            return false;
        }

        /** 时间只在首次建立基准时使用。后续自己写入、重复通知、仅改时间戳都不会再次入队。 */
        boolean observe() throws IOException {
            boolean changed;
            boolean restored;
            synchronized (target) {
                var now = read();
                if (now.equals(observed)) return false;
                changed = observed != null;
                restored = changed && observed.missing() && !now.missing();
                boolean ownWrite = target.published != null && Objects.equals(now.product, target.published.product)
                        && changed && now.inputs.equals(observed.inputs);
                if (now.equals(target.published) || ownWrite) dirty.markClean();
                else if (changed || now.missing() || now.product == null || newerSource()) dirty.markDirty();
                observed = now;
            }
            if (changed || dirty.isDirty()) owner.markDirty();
            return restored || dirty.isDirty() && !observed.missing();
        }

        void check(BooleanSupplier valid, BakeFunction generate) throws IOException {
            observe();
            if (queued != null) {
                queue.follow(queued);
                return;
            }
            if (observed.missing()) return;
            if (!dirty.isDirty() && valid.getAsBoolean()) return;
            dirty.markDirty();
            queued = new CompletableFuture<>();
            try {
                queue.generate(port -> {
                    try {
                        if (!retired) publish(port, generate, valid);
                        queued.complete(null);
                    } catch (IOException failure) {
                        var error = new UncheckedIOException("生成成品失败 " + key.product, failure);
                        queued.completeExceptionally(error);
                        throw error;
                    } catch (RuntimeException | Error failure) {
                        queued.completeExceptionally(failure);
                        throw failure;
                    } finally {
                        queued = null;
                    }
                });
            } catch (RuntimeException rejected) {
                queued = null;
                throw rejected;
            }
        }

        void publish(BakePort port, BakeFunction generate, BooleanSupplier valid) throws IOException {
            try {
                synchronized (target) {
                    var before = read();
                    if (before.missing()) {
                        observed = before;
                        dirty.markDirty();
                        return;
                    }
                    if (before.equals(target.published) && valid.getAsBoolean()) {
                        observed = before;
                        dirty.markClean();
                        return;
                    }
                    dirty.markClean();
                    generate(port, generate, valid, before, true);
                }
            } catch (Throwable failure) {
                dirty.markDirty();
                throw failure;
            } finally {
                owner.markDirty();
            }
        }

        private void generate(BakePort port, BakeFunction action, BooleanSupplier valid, Version before,
                              boolean requireProduct) throws IOException {
            var output = key.product;
            Files.createDirectories(output.getParent());
            checkTarget(root, output);
            Path backup = before.product == null ? null : backup(output);
            observed = before;
            Version after;
            try {
                action.bake(port);
                after = read();
                if (before.inputs.equals(after.inputs) && (requireProduct && after.product == null || !valid.getAsBoolean()))
                    throw new IOException("生成函数未写出有效成品 " + output);
            } catch (Throwable failure) {
                // 恢复也失败时保留备份，不能在 finally 中删除唯一完整的版本。
                try { restore(backup); }
                catch (IOException restoreFailure) { failure.addSuppressed(restoreFailure); }
                throw failure;
            }
            if (!before.inputs.equals(after.inputs)) {
                restore(backup);
                dirty.markDirty();
                event.markDirty();
                return;
            }
            observed = after;
            if (after.product != null) target.published = after;
            if (backup != null) Files.deleteIfExists(backup);
        }

        private static Path backup(Path output) throws IOException {
            Path copy = Files.createTempFile(output.getParent(), ".bake-", ".tmp");
            try {
                return Files.copy(output, copy, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
            } catch (IOException failure) {
                Files.deleteIfExists(copy);
                throw failure;
            }
        }

        private void restore(Path backup) throws IOException {
            if (backup == null) Files.deleteIfExists(key.product);
            else Files.move(backup, key.product, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
