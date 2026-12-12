package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.data.codec.DataObjectCodec;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackBaker;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackRegistry.MethodInfo;
import org.blackhuhu.commandsystem.api.database.control_pack.ControlPackRegistry.RenderInfo;
import org.blackhuhu.commandsystem.api.database.control_pack.RegisterControlPackMethod;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker.Asset;
import org.blackhuhu.commandsystem.api.database.control_pack.render.ControlPackRenderBaker.Format;
import org.blackhuhu.commandsystem.api.database.control_pack.render.RegisterControlPackRender;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.auto_register.control_pack.building.BuildingShellBaker;
import org.blackhuhu.commandsystem.auto_register.control_pack.building.BuildingShellReader;
import org.blackhuhu.commandsystem.register_list.ControlPackMethodRegister;
import org.blackhuhu.commandsystem.subsystem.database.control_pack.ControlPackRegistryImpl;
import org.blackhuhu.commandsystem.util.Side;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** 真实 FML 扫描，覆盖按逻辑端选版、不同外观格式共存和每个运行时独立的首次构造。 */
public final class ControlPackRegistrationCheck {
    private static final AtomicInteger created = new AtomicInteger();
    private static final Format V1 = new Format("demo", 1);
    private static final Format V2 = new Format("demo", 2);

    @Version("1.9") @RegisterControlPackMethod(key = "demo")
    @RegisterControlPackRender(type = "demo", formatVersion = 3, side = Side.SERVER)
    private static final class Loser {} // 落选后不应装配，也就不需要实现接口。

    @Version("1.10") @RegisterControlPackMethod(key = "demo")
    private static class Common implements ControlPackBaker {
        Common() { created.incrementAndGet(); }
        @Override public DataObject bake(Input input, DataObjectCodec codec) { return codec.builder().build(); }
    }

    @Version("1.10.0") @RegisterControlPackMethod(key = "demo", side = Side.SERVER)
    private static final class Equal extends Common {}

    @Version("2") @RegisterControlPackMethod(key = "demo", side = Side.CLIENT)
    private static final class Client extends Common {}

    @Version("1") @RegisterControlPackMethod(key = "Demo", side = Side.SERVER)
    private static final class Server extends Common {}

    @RegisterControlPackMethod(key = "missing")
    private static final class Missing extends Common {}

    @Version("1.10") @RegisterControlPackRender(type = "demo", formatVersion = 2, side = Side.SERVER)
    private static final class Baker implements ControlPackRenderBaker {
        Baker() { created.incrementAndGet(); }
        @Override public List<String> entries(ControlPackBaker.Input input) { return List.of(); }
        @Override public void bake(String entry, ControlPackBaker.Input input, OutputStream output) {}
    }

    @Version("1") @RegisterControlPackRender(type = "demo", formatVersion = 1, side = Side.CLIENT)
    private static class FirstReader implements ControlPackRenderBaker.Reader<String> {
        FirstReader() { created.incrementAndGet(); }
        @Override public String load(Asset asset, InputStream input) { return "test"; }
    }

    @Version("1") @RegisterControlPackRender(type = "demo", formatVersion = 2, side = Side.CLIENT)
    private static final class SecondReader extends FirstReader {}

    @Version("2") @RegisterControlPackRender(type = "demo", formatVersion = 2, side = Side.CLIENT)
    private static final class NewReader extends FirstReader {}

    @Version("1") @RegisterControlPackRender(type = "invalid", formatVersion = 1, side = Side.COMMON)
    private static final class InvalidSide {}

    @Version("1") @RegisterControlPackRender(type = "invalid", formatVersion = 0, side = Side.SERVER)
    private static final class InvalidFormat {}

    @Version("1") @RegisterControlPackRender(type = "invalid", formatVersion = 1, side = Side.CLIENT)
    private static final class WrongReader {}

    public static void main(String[] args) throws Exception {
        var bridge = new ControlPackMethodRegister();
        scan(bridge, Dist.CLIENT, "base", Loser.class, FirstReader.class, SecondReader.class, Server.class,
                BuildingShellBaker.class, BuildingShellReader.class);
        scan(bridge, Dist.CLIENT, "addon", Common.class, Client.class, Baker.class, NewReader.class, Missing.class);
        scan(bridge, Dist.CLIENT, "equal", Equal.class);
        var server = bridge.create(Side.SERVER);
        var client = bridge.create(Side.CLIENT);
        check(server.methods().get("demo").equals(new MethodInfo("demo", "1.10", "addon"))
                && client.methods().get("demo").equals(new MethodInfo("demo", "2", "addon")), "按端选版或来源错误");
        check(server.renderBakers().get("demo").equals(new RenderInfo(V2, "1.10", "addon"))
                && client.renderReaders().get(V2).equals(new RenderInfo(V2, "2", "addon")), "格式版本不参与实现版本比较");
        check(server.renderReaders().isEmpty() && client.renderBakers().isEmpty()
                && server.method("missing") == null && client.method("Demo") == null, "读取了未登记或其他端的声明");
        check(server.renderBaker("building.shell") instanceof BuildingShellBaker
                && client.renderReader(new Format("building.shell", 1)) instanceof BuildingShellReader, "建筑外观内置登记缺失");
        expect(UnsupportedOperationException.class, () -> server.methods().clear());
        check(created.get() == 0, "扫描、冻结或枚举提前构造了实例");
        concurrent(server);
        check(server.method("demo").getClass() == Common.class && server.method("Demo") instanceof Server
                && client.method("demo") instanceof Client, "大小写、先登记项或端别不正确");
        check(server.renderBaker("demo") instanceof Baker && client.renderReader(V1) instanceof FirstReader
                && client.renderReader(V2) instanceof NewReader && client.renderReader(new Format("demo", 3)) == null,
                "旧格式被新格式覆盖或向未知格式回退");
        var second = bridge.create(Side.SERVER);
        check(second.method("demo") != server.method("demo") && second.renderBaker("demo") != server.renderBaker("demo"),
                "不同运行时共用了实例");
        var dedicated = new ControlPackMethodRegister();
        scan(dedicated, Dist.DEDICATED_SERVER, "dedicated", Common.class, Client.class, Baker.class, WrongReader.class);
        check(dedicated.create(Side.CLIENT).renderReaders().isEmpty()
                && dedicated.create(Side.SERVER).method("demo").getClass() == Common.class, "独立服务端装配了客户端实现");
        scan(dedicated, Dist.CLIENT, "client", WrongReader.class);
        expect(IllegalArgumentException.class, () -> dedicated.create(Side.CLIENT));
        expect(RuntimeException.class, () -> scan(bridge, Dist.CLIENT, "bad", InvalidSide.class));
        expect(RuntimeException.class, () -> scan(bridge, Dist.CLIENT, "bad", InvalidFormat.class));
        contracts();
        System.out.println("ControlPackRegistrationCheck passed");
    }

    private static void concurrent(ControlPackRegistryImpl registry) throws Exception {
        try (var executor = Executors.newFixedThreadPool(8)) {
            var start = new CyclicBarrier(8);
            var calls = new java.util.ArrayList<Future<ControlPackBaker>>();
            for (int i = 0; i < 8; i++) calls.add(executor.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return registry.method("demo");
            }));
            for (var call : calls) check(call.get(5, TimeUnit.SECONDS) == registry.method("demo"), "并发查询实例不同");
            check(created.get() == 1, "并发首次构造执行多次");
        }
    }

    private static void contracts() throws Exception {
        expect(IllegalArgumentException.class, () -> new ControlPackRegistryImpl(Side.COMMON));
        var client = new ControlPackRegistryImpl(Side.CLIENT);
        var server = new ControlPackRegistryImpl(Side.SERVER);
        var method = new MethodInfo("test", "1", "base");
        var render = new RenderInfo(V1, "1", "base");
        expect(IllegalStateException.class, () -> client.method("test"));
        expect(NullPointerException.class, () -> client.registerMethod(method, null));
        expect(IllegalArgumentException.class, () -> client.registerMethod(new MethodInfo(" ", "1", "base"), Common::new));
        expect(IllegalArgumentException.class, () -> client.registerRenderBaker(render, Baker::new));
        expect(IllegalArgumentException.class, () -> server.registerRenderReader(render, FirstReader::new));
        server.registerRenderBaker(render, Baker::new);
        expect(IllegalArgumentException.class, () -> server.registerRenderBaker(new RenderInfo(V2, "2", "base"), Baker::new));
        var attempts = new AtomicInteger();
        client.registerMethod(method, () -> switch (attempts.incrementAndGet()) {
            case 1 -> throw new IllegalArgumentException("模拟构造失败");
            case 2 -> null;
            default -> new Common();
        });
        expect(IllegalArgumentException.class, () -> client.registerMethod(method, Common::new));
        client.freeze();
        client.freeze();
        expect(IllegalStateException.class, () -> client.registerMethod(method, Common::new));
        expect(IllegalArgumentException.class, () -> client.method("test"));
        expect(IllegalStateException.class, () -> client.method("test"));
        check(client.method("test") == client.method("test") && attempts.get() == 3, "失败或空值被缓存");
    }

    private static void scan(ControlPackMethodRegister bridge, Dist dist, String provider, Class<?>... types) throws Exception {
        AutoRegistry.scan(VersionRegistrationCheck.read(types), dist, provider, Map.of(
                RegisterControlPackMethod.class.getName(), bridge, RegisterControlPackRender.class.getName(), bridge));
    }

    @FunctionalInterface private interface Action { void run() throws Exception; }

    private static void expect(Class<? extends RuntimeException> type, Action action) throws Exception {
        try {
            action.run();
        } catch (RuntimeException failure) {
            if (type.isInstance(failure)) return;
            throw failure;
        }
        throw new AssertionError("缺少预期异常 " + type.getSimpleName());
    }

    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }
}
