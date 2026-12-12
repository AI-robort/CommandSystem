package org.blackhuhu.commandsystem.subsystem.database.control_pack;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.blackhuhu.commandsystem.api.DataObject;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackBaker;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackRegistry.MethodInfo;
import org.blackhuhu.commandsystem.register_list.DataObjectTypeRegister;
import org.blackhuhu.commandsystem.util.Side;

import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** 不启动游戏。使用实际编解码器、工作线程和临时控制包，核对依赖记录及发布边界。 */
public final class PackBakesCheck {
    private static final String PACK = "custom.example";
    private static final DataObjectCodec OBJECTS = DataObjectTypeRegister.builtins().create();

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("control-pack-bakes-");
        try {
            Path pack = Files.createDirectories(root.resolve("custom/example"));
            Files.writeString(pack.resolve("pack.json"), "{}");
            dependencies(root, pack);
            concurrency(root, pack);
            sources(root, pack);
            System.out.println("PackBakesCheck passed");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private static void register(ControlPackRegistryImpl registry, String key, ControlPackBaker method) {
        registry.registerMethod(new MethodInfo(key, "1", "test"), () -> method);
    }

    private static void dependencies(Path root, Path pack) throws Exception {
        var registry = new ControlPackRegistryImpl(Side.SERVER);
        var reads = new AtomicInteger();
        var changed = new ArrayList<String>();
        Path cost = Files.writeString(pack.resolve("cost"), "12");
        register(registry, "cost", (input, objects) -> {
            reads.incrementAndGet();
            return objects.fromMap(Map.of("n", Integer.parseInt(input.readText("cost").trim())));
        });
        register(registry, "left", (input, objects) -> input.data("cost").with("left", true));
        register(registry, "right", (input, objects) -> input.data("cost").with("right", true));
        register(registry, "tech", (input, objects) -> objects.fromMap(Map.of("cost",
                input.data("left").getInt("n") + input.data("right").getInt("n"))));
        register(registry, "optional", (input, objects) -> {
            String value;
            try { value = input.readText("label"); }
            catch (FileNotFoundException missing) { value = "-"; }
            return objects.fromMap(Map.of("label", value, "members", input.files("parts")));
        });
        register(registry, "group", (input, objects) -> objects.fromMap(Map.of(
                "members", List.of(Map.of("n", Integer.parseInt(input.readText("cost").trim()))))));
        register(registry, "self", (input, objects) -> input.data("self"));
        register(registry, "a", (input, objects) -> input.data("b"));
        register(registry, "b", (input, objects) -> input.data("a"));
        register(registry, "missing", (input, objects) -> input.data("unregistered"));
        register(registry, "broken", (input, objects) -> {
            input.data("new");
            throw new IOException("失败的父级");
        });
        var unpublished = new AtomicReference<DataObject>();
        register(registry, "new", (input, objects) -> {
            unpublished.set(objects.builder().build());
            return unpublished.get();
        });
        registry.freeze();
        try (var bakes = new PackBakes(root, () -> ResourceManager.Empty.INSTANCE, registry, OBJECTS,
                (p, key) -> changed.add(key))) {
            get(bakes.refresh());
            check(reads.get() == 0, "未请求的内容不能提前构造");
            failure(bakes.read(PACK, "self"));
            failure(bakes.read(PACK, "a"));
            failure(bakes.read(PACK, "missing"));
            failure(bakes.read(PACK, "broken"));
            check(!bakes.current(PACK, "new", unpublished.get()), "父级失败时不能发布部分结果");

            var first = get(bakes.read(PACK, "tech"));
            check(first.getInt("cost") == 24 && get(bakes.read(PACK, "tech")) == first && reads.get() == 1,
                    "首次菱形依赖合并，后续读取复用");
            var group = get(bakes.read(PACK, "group"));
            var optional = get(bakes.read(PACK, "optional"));
            check(optional.getList("members").isEmpty() && optional.getString("label").equals("-"), "空目录和缺失输入");
            Files.writeString(pack.resolve("label"), "ok");
            Files.writeString(Files.createDirectories(pack.resolve("parts/more")).resolve("item"), "item");
            Files.writeString(cost, "12\n");
            get(bakes.refresh());
            var added = get(bakes.read(PACK, "optional"));
            check(added != optional && added.getList("members").size() == 1 && added.getString("label").equals("ok"),
                    "缺失的可选输入出现后刷新");
            check(changed.equals(List.of("optional")) && get(bakes.read(PACK, "group")) == group
                    && get(bakes.read(PACK, "tech")) == first, "相同业务字段应复用嵌套快照");
            changed.clear();

            FileTime time = Files.getLastModifiedTime(cost);
            Files.writeString(cost, "13\n");
            Files.setLastModifiedTime(cost, time);
            var asset = get(bakes.submit(() -> bakes.build(PACK, input -> input.data("tech").getInt("cost"))));
            check(asset.value() == 26 && changed.contains("tech") && !bakes.current(PACK, "tech", first),
                    "等长度、时间戳不变的更新也要传播");
            var second = get(bakes.read(PACK, "tech"));
            Files.writeString(cost, "error");
            check(!get(bakes.submit(() -> bakes.valid(asset))), "外观必须复核间接业务依赖");
            failure(bakes.submit(() -> bakes.build(PACK, input -> input.data("tech"))));
            Files.writeString(pack.resolve("label"), "updated");
            int beforeFailure = reads.get();
            get(bakes.refresh());
            check(reads.get() == beforeFailure + 1 && get(bakes.read(PACK, "optional")).getString("label").equals("updated"),
                    "一轮刷新中坏依赖只尝试一次，其他独立更新照常发布");
            check(get(bakes.read(PACK, "tech")) == second, "外层读取回退时不能向新外观提供旧依赖");
            Files.writeString(cost, "15");
            get(bakes.refresh());
            check(get(bakes.read(PACK, "tech")).getInt("cost") == 30, "失败后修复能恢复");
        }
    }

    private static void concurrency(Path root, Path pack) throws Exception {
        var registry = new ControlPackRegistryImpl(Side.CLIENT);
        var started = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var reads = new AtomicInteger();
        var kept = new AtomicReference<ControlPackBaker.Input>();
        register(registry, "gate", (input, objects) -> {
            reads.incrementAndGet();
            kept.set(input);
            started.countDown();
            await(proceed);
            return objects.fromMap(Map.of("thread", Thread.currentThread().getName()));
        });
        var racing = new AtomicReference<DataObject>();
        register(registry, "race", (input, objects) -> {
            racing.set(objects.fromMap(Map.of("value", input.readText("cost"))));
            Files.writeString(pack.resolve("cost"), "16");
            return racing.get();
        });
        registry.freeze();
        try (var bakes = new PackBakes(root, () -> null, registry, OBJECTS, (p, k) -> {})) {
            var canceled = bakes.read(PACK, "gate");
            await(started);
            var other = bakes.read(PACK, "gate");
            check(canceled.cancel(false), "请求可单独取消");
            proceed.countDown();
            var value = get(other);
            check(reads.get() == 1 && value.getString("thread").equals(get(bakes.submit(() -> Thread.currentThread().getName()))),
                    "两次请求只需一次烘焙，外观和业务在同一逻辑端工作队列");
            failure(bakes.submit(() -> kept.get().readBytes("cost")));
            failure(bakes.read(PACK, "race"));
            check(!bakes.current(PACK, "race", racing.get()), "发布时丢弃过期结果");
            check(get(bakes.read(PACK, "race")).getString("value").equals("16"), "下一次可重试");

            var waiting = new CountDownLatch(1);
            var blocked = bakes.submit(() -> {
                waiting.countDown();
                new CountDownLatch(1).await();
                return 0;
            });
            await(waiting);
            var queued = bakes.read(PACK, "gate");
            bakes.close();
            failure(blocked);
            failure(queued);
            check(!bakes.current(PACK, "gate", value), "关闭后不能再交付");
        }
    }

    private static void sources(Path root, Path pack) throws Exception {
        var registry = new ControlPackRegistryImpl(Side.SERVER);
        register(registry, "value", (input, objects) -> objects.fromMap(Map.of("value", input.readText("cost"))));
        registry.freeze();
        var manager = new Resources();
        manager.put("controlpacks/native/pack.json", "{}");
        manager.put("controlpacks/native/cost", "builtin");
        Path builtin = Files.createDirectories(root.resolve("builtin/native"));
        Files.writeString(builtin.resolve("pack.json"), "{}");
        Files.writeString(builtin.resolve("cost"), "disk");
        Files.write(pack.resolve("bad_utf8"), new byte[]{(byte) 0xc3, 0x28});
        duplicateArchive(root.resolve("custom/duplicate.zip"));
        Path zip = root.resolve("custom/example.ZIP");
        try (var output = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (String path : List.of("demo/pack.json", "demo/cost", "demo/images/b", "demo/images/a", "other",
                    "demo/../escape", "demo/large")) {
                output.putNextEntry(new ZipEntry(path));
                output.write(path.endsWith("/large") ? new byte[(4 << 20) + 1] : path.getBytes(StandardCharsets.UTF_8));
                output.closeEntry();
            }
        }
        var sources = new PackSources(root, () -> manager);
        check(sources.file("builtin.native", "cost").equals("sample:controlpacks/native/cost"), "文件网定位优先使用内置资源");
        check(Path.of(sources.file(PACK, "cost")).equals(pack.resolve("cost").toAbsolutePath()), "文件网和烘焙选择同一目录");
        check(manager.opens.get() == 0, "定位文件不读取正文");
        var count = new AtomicInteger();
        try (var bakes = new PackBakes(root, () -> { count.incrementAndGet(); return manager; },
                registry, OBJECTS, (p, k) -> {})) {
            failure(bakes.read("builtin.native", "unknown"));
            check(count.get() == 0, "未知方法不得打开来源");
            check(get(bakes.submit(bakes::packs)).equals(Set.of(PACK, "builtin.native")), "同名包只枚举一次");
            failure(bakes.read("custom.duplicate", "value"));
            failure(bakes.submit(() -> bakes.build(PACK, input -> input.readText("bad_utf8"))));
            check(get(bakes.read("builtin.native", "value")).getString("value").equals("builtin"), "资源优先");
            var large = new Object() {
                @Override public int hashCode() { throw new AssertionError("批量校验不应散列成品"); }
            };
            PackBakes.Work<Object> probe = input -> {
                input.readText("cost");
                return large;
            };
            var assetA = get(bakes.submit(() -> bakes.build("builtin.native", probe)));
            var assetB = get(bakes.submit(() -> bakes.build("builtin.native", probe)));
            var dataAsset = get(bakes.submit(() -> bakes.build("builtin.native", input -> input.data("value"))));
            int opened = manager.opens.get();
            var valid = get(bakes.submit(() -> bakes.validTogether("builtin.native", List.of(assetA, assetB, dataAsset))));
            check(valid.size() == 3 && manager.opens.get() == opened + 1,
                    "独立外观引用共用一次文件检查，不能按内容合并");
            manager.put("controlpacks/native/cost", "reloaded");
            check(get(bakes.submit(() -> bakes.validTogether("builtin.native", List.of(assetA, dataAsset)))).isEmpty(),
                    "下一批重新核对正文，不能复用上一轮摘要");
            manager.files.clear();
            check(get(bakes.read("builtin.native", "value")).getString("value").equals("disk"), "资源撤销后重选磁盘");
            var prior = get(bakes.submit(() -> bakes.build(PACK, input -> input.data("value"))));
            check(prior.value().getString("value").equals("16"), "目录优先");
            Files.delete(pack.resolve("pack.json"));
            check(sources.file(PACK, "cost").equals("zip:" + zip.toAbsolutePath() + "!/demo/cost"),
                    "归档文件定位保留清单目录");
            failure(bakes.submit(() -> sources.file(PACK, "../other")));
            failure(bakes.submit(() -> sources.file(PACK, "other")));
            failure(bakes.submit(() -> sources.file("custom.duplicate", "cost")));
            check(!get(bakes.submit(() -> bakes.sameSource(prior))) && !bakes.current(PACK, "value", prior.value()),
                    "丢弃跨来源旧结果");
            check(get(bakes.read(PACK, "value")).getString("value").equals("demo/cost"), "切换到单层 ZIP");
            var names = get(bakes.submit(() -> bakes.build(PACK, input -> input.files("images/"))));
            check(names.value().equals(List.of("images/a", "images/b")), "包根相对路径排序");
            var all = get(bakes.submit(() -> bakes.build(PACK, input -> input.files(""))));
            check(all.value().equals(List.of("cost", "images/a", "images/b", "large", "pack.json")),
                    "清单不能包含 ZIP 包根外部条目或越界名称");
            for (String bad : List.of("other", "../other", "/other", "demo\\cost", "file:path", "large")) {
                failure(bakes.submit(() -> bakes.build(PACK, input -> input.readBytes(bad))));
            }
            Files.delete(zip);
            get(bakes.refresh());
            failure(bakes.read(PACK, "value"));
        }
    }

    /** 标准输出流拒绝重名，所以先写等长名字，再同步替换本地文件头和中央目录的第二个名字。 */
    private static void duplicateArchive(Path path) throws IOException {
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            for (String name : List.of("pack.json", "cost", "twin")) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write(1);
                zip.closeEntry();
            }
        }
        byte[] contents = Files.readAllBytes(path);
        byte[] old = "twin".getBytes(StandardCharsets.UTF_8);
        byte[] replacement = "cost".getBytes(StandardCharsets.UTF_8);
        int count = 0;
        for (int i = 0; i <= contents.length - old.length; i++) {
            if (Arrays.equals(contents, i, i + old.length, old, 0, old.length)) {
                System.arraycopy(replacement, 0, contents, i, old.length);
                count++;
            }
        }
        check(count == 2, "测试 ZIP 需要同时修改两个文件名");
        Files.write(path, contents);
    }

    private static final class Resources implements ResourceManager {
        final Map<ResourceLocation, Resource> files = new HashMap<>();
        final AtomicInteger opens = new AtomicInteger();

        void put(String path, String text) {
            files.put(ResourceLocation.fromNamespaceAndPath("sample", path), new Resource(null, () -> {
                opens.incrementAndGet();
                return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
            }));
        }

        @Override public Optional<Resource> getResource(ResourceLocation id) { return Optional.ofNullable(files.get(id)); }
        @Override public Set<String> getNamespaces() { return Set.of("sample"); }
        @Override public Stream<PackResources> listPacks() { return Stream.empty(); }
        @Override public List<Resource> getResourceStack(ResourceLocation id) { throw new UnsupportedOperationException(); }
        @Override public Map<ResourceLocation, List<Resource>> listResourceStacks(String path, Predicate<ResourceLocation> filter) {
            throw new UnsupportedOperationException();
        }

        @Override public Map<ResourceLocation, Resource> listResources(String path, Predicate<ResourceLocation> filter) {
            var result = new HashMap<ResourceLocation, Resource>();
            files.forEach((id, resource) -> {
                if (id.getPath().startsWith(path + "/") && filter.test(id)) result.put(id, resource);
            });
            return result;
        }
    }

    private static void await(CountDownLatch latch) throws IOException {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) throw new IOException("烘焙超时");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException(interrupted);
        }
    }

    private static <T> T get(CompletableFuture<T> result) throws Exception { return result.get(10, TimeUnit.SECONDS); }

    private static void failure(CompletableFuture<?> result) throws Exception {
        try {
            get(result);
            throw new AssertionError("无效操作应失败");
        } catch (ExecutionException expected) {
            if (!(expected.getCause() instanceof Exception)) throw expected;
        }
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
