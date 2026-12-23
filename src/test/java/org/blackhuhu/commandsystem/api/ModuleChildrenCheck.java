package org.blackhuhu.commandsystem.api;

import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.database.annotation.RegisterDefaultFile;
import org.blackhuhu.commandsystem.api.database.cache.BakeFunction;
import org.blackhuhu.commandsystem.api.database.cache.BakePort;
import org.blackhuhu.commandsystem.api.database.registry.DatabaseRegistry;
import org.blackhuhu.commandsystem.api.database.storage.DataStorage;
import org.blackhuhu.commandsystem.api.database.storage.ModuleChildren;
import org.blackhuhu.commandsystem.api.subsystem.file_save.Config;
import org.blackhuhu.commandsystem.api.subsystem.file_save.ConfigWriter;
import org.blackhuhu.commandsystem.api.subsystem.file_save.RegisterFileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.DataObject;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.Bake;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.database.annotation.RegisterDatabase;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.module.Module;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.subsystem.file_save.FileModule;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.util.version.Version;
import org.blackhuhu.commandsystem.database.ClientManager;
import org.blackhuhu.commandsystem.database.ServerAccountManager;
import org.blackhuhu.commandsystem.util.Side;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** 只用管理器和注册接口。测试端口立即执行生成函数，不产生文件或线程。 */
public final class ModuleChildrenCheck {
    private static final List<Class<?>> loaded = new ArrayList<>();
    private static final List<String> builds = new ArrayList<>();
    private static final List<BakeFunction> generated = new ArrayList<>();
    private static final BakePort port = new BakePort() {
        @Override public void submit(BakeFunction function) { function.bake(this); }
    };
    private static final ConfigWriter writer = new ConfigWriter() {
        @Override public Side side() { return Side.SERVER; }
        @Override public DataObject get(String key) { throw new AssertionError("未配置文件读取 " + key); }
        @Override public Map<ResourceLocation, DataObject> manifests(String folder) { return Map.of(); }
        @Override public List<String> localFolders(String folder) { return List.of("local"); }
        @Override public void build(String directory, ResourceLocation template) { builds.add(directory); }
    };

    private static class Base implements DataStorage {
        Base() { loaded.add(getClass()); }
        @Override public boolean has(String key, Class<?> type, Class<?>... required) { return false; }
    }

    @Version("1") @RegisterDatabase("root_file")
    static class Root extends Base implements Config, BakeFunction {
        private ModuleChildren modules;
        @Override public void init(DataObject shared) {
            modules = shared.get(CHILDREN).orElseThrow().toJava(ModuleChildren.class);
        }
        @Override public void create(ConfigWriter writer) {
            writer.build("root", null);
        }
        @Override public void bake(BakePort port) {
            port.submit(p -> generated.add(this));
        }
    }

    static class Child extends Base implements FileModule {
        @Override public Optional<File> resolve(String path) { return Optional.empty(); }
    }

    @Version("1") @RegisterFileModule("both")
    static class Both extends Child implements Config, BakeFunction {
        @Override public void create(ConfigWriter input) {
            check(input == writer && input.localFolders("custom").equals(List.of("local")), "写入头传递错误");
            input.build(getClass().getSimpleName(), null);
        }
        @Override public void bake(BakePort input) {
            check(input == port, "端口传递错误");
            input.submit(p -> generated.add(this));
        }
    }

    static class Inherited extends Both {}

    static class Annotated extends Both {
        @Override @RegisterDefaultFile public void create(ConfigWriter input) { super.create(input); }
        @Override @Bake public void bake(BakePort input) { super.bake(input); }
        @Bake void separate(BakePort input) { throw new AssertionError("其他入口不应随接口调用执行"); }
    }

    @Version("1") @RegisterFileModule("defaults")
    static class Defaults extends Child implements Config {
        @Override public void create(ConfigWriter input) { input.build("onlyDefault", null); }
    }

    @Version("1") @RegisterFileModule("baking")
    static class Baking extends Child implements BakeFunction {
        @Override public void bake(BakePort input) { input.submit(p -> generated.add(this)); }
    }

    @Version("1") @RegisterFileModule("plain")
    static class Plain extends Child {
        @Bake void bake(BakePort input) { throw new AssertionError("只标注方法不代表实现了接口"); }
    }

    @Version("1") @RegisterDatabase("root_file/both")
    static class Flat extends Base {}

    private interface Retryable {}
    static class Retry extends Child implements Retryable {
        static int attempts;
        @Override public void init(DataObject data) {
            if (++attempts == 1) throw new IllegalStateException("first attempt");
        }
    }

    public static void main(String[] args) throws Exception {
        var rules = RegistryScan.rules();
        RegistryScan.scan(VersionRegistrationCheck.read(Root.class, Both.class, Defaults.class,
                Baking.class, Plain.class, Flat.class), Dist.CLIENT, "children", rules);
        RegistryScan.registerMembers(rules, Dist.CLIENT);
        ClientManager.Lifecycle.start();
        ServerAccountManager.Lifecycle.start();
        try {
            var server = ServerAccountManager.getInstance();
            var registry = server.getRegistry();
            var root = registry.storages().get(List.of("root_file"));
            check(loaded.isEmpty(), "扫描或查询构造了模块");
            invalid(root);
            List<Config> both = root.children(Config.class, BakeFunction.class, FileModule.class);
            check(both.size() == 1 && both.getFirst() instanceof Both && loaded.equals(List.of(Both.class)),
                    "需要同一注册类实现所有接口，不能提前加载父项或未命中项");
            check(root.children(BakeFunction.class, Config.class).getFirst() == both.getFirst(),
                    "转换为其他主接口不应创建另一实例");
            expect(UnsupportedOperationException.class, both::clear);
            check(server.children(FileModule.class).isEmpty(), "顶层误取到文件子模块");
            check(server.children(BakeFunction.class).getFirst() == root.get(), "管理器未复用当前注册表实例");
            List<Module> top = registry.children();
            check(top.size() == 2 && top.contains(root.get()) && top.stream().anyMatch(Flat.class::isInstance),
                    "必须按路径分段筛选直属子项");
            verifyDispatch(registry, root, both);
            check(!loaded.contains(Plain.class), "未命中类被提前加载");
            check(root.children().size() == 6 && loaded.contains(Plain.class), "无参 children 未返回全部直属项");
            check(registry.storages().get(List.of("root_file", "both")).children().isEmpty(), "叶子误取兄弟节点");
            var client = ClientManager.getInstance().getRegistry().storages().get(List.of("root_file"));
            check(client.children(BakeFunction.class, Config.class).size() == 1
                    && client.children(Config.class).getFirst() != both.getFirst(), "手动登记或实例跨逻辑端共享");
            registry.fileRegistry().register("retry", Retry.class);
            expect(IllegalStateException.class, () -> root.children(Retryable.class));
            check(root.children(Retryable.class).size() == 1 && Retry.attempts == 2, "初始化失败应允许重试");
            var modules = ((Root) root.get()).modules;
            ServerAccountManager.Lifecycle.stop();
            expect(IllegalStateException.class, modules::children);
            expect(IllegalStateException.class, root::children);
            check(client.children(Config.class).size() == 2, "服务端停止后客户端的子项不可用");
        } finally {
            ServerAccountManager.Lifecycle.stop();
            ClientManager.Lifecycle.stop();
        }
        System.out.println("ModuleChildrenCheck passed: typed lists, lazy filtering, chaining, one registration per entry");
    }

    private static void verifyDispatch(DatabaseRegistry registry, DatabaseRegistry.Storage root, List<Config> before) {
        registry.fileRegistry().register("inherited", Inherited.class);
        registry.fileRegistry().register("annotated", Annotated.class);
        check(before.size() == 1, "之前返回的列表被后续注册改动");
        var all = root.children(BakeFunction.class, Config.class);
        check(all.size() == 3 && all.get(1) instanceof Inherited && all.get(2) instanceof Annotated,
                "未识别继承接口或手动注册顺序错误");
        var annotated = registry.storages().get(List.of("root_file", "annotated"));
        check(annotated.defaultFiles().keySet().equals(Set.of("create"))
                && annotated.bakes().keySet().equals(Set.of("bake", "separate")), "重复登记或遗漏独立的注解方法");
        var inherited = registry.storages().get(List.of("root_file", "inherited"));
        check(inherited.defaultFiles().containsKey("create") && inherited.bakes().containsKey("bake"),
                "继承入口未登记");
        root.defaultFiles().get("create").create(writer);
        check(builds.equals(List.of("root")), "父模块只应准备自身的默认文件");
        builds.clear();
        // 验证查询结果可直接调用。正式事件依照声明逐一分派，父模块不再转发写入头。
        root.children(Config.class).forEach(child -> child.create(writer));
        check(builds.equals(List.of("Both", "onlyDefault", "Inherited", "Annotated")),
                "默认文件子模块查询错误 " + builds);
        check(!loaded.contains(Baking.class), "默认文件筛选唤醒了纯烘焙模块");
        root.bakes().get("bake").bake(port);
        check(generated.equals(List.of(root.get())), "父模块不应重复检查已登记的子项");
        generated.clear();
        ((Root) root.get()).modules.children(BakeFunction.class).forEach(child -> child.bake(port));
        check(generated.equals(root.children(BakeFunction.class)) && generated.size() == 4,
                "烘焙子模块查询或实例复用错误");
        builds.clear();
        generated.clear();
        annotated.defaultFiles().values().forEach(f -> f.create(writer));
        annotated.bakes().get("bake").bake(port);
        inherited.defaultFiles().get("create").create(writer);
        inherited.bakes().get("bake").bake(port);
        check(builds.equals(List.of("Annotated", "Inherited")) &&
                generated.equals(List.of(annotated.get(), inherited.get())), "注册入口与 children 取得的实例不一致");
    }

    private static void invalid(ModuleChildren modules) {
        expect(NullPointerException.class, () -> modules.children(null));
        expect(NullPointerException.class, () -> modules.children(Config.class, (Class<?>[]) null));
        expect(NullPointerException.class, () -> modules.children(Config.class, (Class<?>) null));
        expect(IllegalArgumentException.class, () -> modules.children(Both.class));
        expect(IllegalArgumentException.class, () -> modules.children(Config.class, Both.class));
        check(loaded.isEmpty(), "非法参数触发加载");
    }

    private static void expect(Class<? extends RuntimeException> kind, Runnable action) {
        try { action.run(); }
        catch (RuntimeException error) {
            if (kind.isInstance(error)) return;
            throw error;
        }
        throw new AssertionError("未报告错误 " + kind);
    }

    private static void check(boolean result, String message) {
        if (!result) throw new AssertionError(message);
    }
}
