package org.blackhuhu.commandsystem.register_list;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.Commandsystem;
import org.blackhuhu.commandsystem.api.AutoRegistry;
import org.blackhuhu.commandsystem.api.sub_system.lua.lua_register.LuaApiHost;
import org.blackhuhu.commandsystem.api.util.version.Version;
import org.blackhuhu.commandsystem.auto_register.lua.CommandLuaHost;
import org.blackhuhu.commandsystem.auto_register.lua.FlowLuaHost;
import org.blackhuhu.commandsystem.util.Side;
import org.blackhuhu.commandsystem.version.VersionManager;
import org.blackhuhu.commandsystem.version.VersionManager.Entry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** FML 扫描时只登记类名。逻辑端的 Lua 模块从胜出类中筛选本端函数并构造宿主。 */
public final class LuaApiHostRegister implements AutoRegistry.VersionedRegistryHandler {
    public record Host(Class<?> type, String version, String provider) {}

    private final Map<String, Entry<String>> declarations = new LinkedHashMap<>();
    private final VersionManager<String, String> versions = new VersionManager<>("lua/host", declarations);

    @Override
    public void register(ModFileScanData.AnnotationData data, Dist dist, String modId, String version) {
        if (dist != Dist.CLIENT && Boolean.TRUE.equals(data.annotationData().get("clientOnly"))) return;
        declare((String) data.annotationData().getOrDefault("key", ""), data.clazz().getClassName(), modId, version);
    }

    private void declare(String key, String name, String modId, String version) {
        versions.register(key.isEmpty() ? name : key, new Entry<>(version, modId, name, name));
    }

    /** 独立 JVM 使用同一份内置宿主声明，游戏内统一走 FML 的扫描结果。 */
    public static LuaApiHostRegister builtins() {
        var bridge = new LuaApiHostRegister();
        for (var type : List.of(CommandLuaHost.class, FlowLuaHost.class)) {
            bridge.declare(type.getDeclaredAnnotation(LuaApiHost.class).key(), type.getName(),
                    Commandsystem.MODID, type.getDeclaredAnnotation(Version.class).value());
        }
        return bridge;
    }

    /** clientOnly 只限制物理端。集成服务端仍按每个方法的 runSide 决定可见性。 */
    public List<Host> hosts(Side side) {
        if (Objects.requireNonNull(side) == Side.COMMON) throw new IllegalArgumentException("需要具体的 Lua 运行端");
        var loader = Thread.currentThread().getContextClassLoader();
        var result = new ArrayList<Host>(declarations.size());
        for (var entry : declarations.values()) {
            try {
                Class<?> type = Class.forName(entry.member(), false, loader);
                result.add(new Host(type, entry.implementationVersion(), entry.provider()));
            } catch (ClassNotFoundException error) {
                throw new IllegalArgumentException("找不到 Lua 宿主 " + side + " / " + entry.member(), error);
            }
        }
        return List.copyOf(result);
    }
}
