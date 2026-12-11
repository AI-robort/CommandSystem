package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import org.blackhuhu.commandsystem.api.database.file_web.RegisterWebNodeFactory;
import org.blackhuhu.commandsystem.api.database.file_web.WebNodeFactory;
import org.blackhuhu.commandsystem.api.database.file_web.detail_file.LuaFileDetail;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.auto_register.file_web.LuaFileNodeFactory;
import org.blackhuhu.commandsystem.register_list.WebNodeFactoryRegister;
import org.blackhuhu.commandsystem.util.Side;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/** 用 FML 的扫描结果检查内置 Lua 工厂及同后缀的跨端版本选择。 */
public final class WebNodeFactoryRegisterCheck {
    private static int created;

    @Version("1.9") @RegisterWebNodeFactory(suffix = "Text")
    private static class Old implements WebNodeFactory<String> {
        Old() { created++; }
        @Override public Class<String> type() { return String.class; }
        @Override public String parse(String path, byte[] bytes) { return new String(bytes, StandardCharsets.UTF_8); }
    }

    @Version("1.10") @RegisterWebNodeFactory(suffix = "TEXT")
    private static final class Common extends Old {}

    @Version("2") @RegisterWebNodeFactory(suffix = "text", side = Side.CLIENT)
    private static final class Client extends Old {}

    @Version("1") @RegisterWebNodeFactory(suffix = "server", side = Side.SERVER)
    private static final class Server extends Old {}

    public static void main(String[] args) throws Exception {
        var bridge = scan(Dist.CLIENT);
        var client = bridge.create(Side.CLIENT);
        var server = bridge.create(Side.SERVER);
        check(created == 0, "扫描和装配不能构造工厂");
        check(client.apply("server") == null && server.apply("unknown") == null, "不应查到其他端或未登记工厂");
        var text = server.apply("Text");
        check(text instanceof Common && text == server.apply("text") && created == 1, "规范化后缀并复用胜出工厂");
        check(client.apply("text") instanceof Client && server.apply("server") instanceof Server,
                "客户端覆盖及服务端专属声明应分别生效");
        check(bridge.create(Side.SERVER).apply("text") != text, "新运行时不能复用之前的工厂");

        var lua = server.apply("LUA");
        check(lua instanceof LuaFileNodeFactory && lua.type() == LuaFileDetail.class, "未扫描到内置 Lua 工厂");
        check(client.apply("lua") instanceof LuaFileNodeFactory && client.apply("lua") != lua,
                "默认 COMMON 声明必须在两端独立生效");
        var dedicated = scan(Dist.DEDICATED_SERVER);
        check(dedicated.create(Side.CLIENT).apply("lua") == null, "独立服务端不应装配客户端声明");
        check(dedicated.create(Side.SERVER).apply("lua") instanceof LuaFileNodeFactory, "独立服务端缺少 Lua 工厂");
        System.out.println("WebNodeFactoryRegisterCheck passed");
    }

    private static WebNodeFactoryRegister scan(Dist dist) throws Exception {
        var bridge = new WebNodeFactoryRegister();
        AutoRegistry.scan(VersionRegistrationCheck.read(LuaFileNodeFactory.class, Common.class, Client.class,
                Old.class, Server.class), dist, "test", Map.of(RegisterWebNodeFactory.class.getName(), bridge));
        return bridge;
    }

    private static void check(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
