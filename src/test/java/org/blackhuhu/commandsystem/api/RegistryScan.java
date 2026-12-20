package org.blackhuhu.commandsystem.api;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.neoforgespi.language.ModFileScanData;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.AutoRegistry;
import org.blackhuhu.commandsystem.api.zzz_read_only_interface.AutoRegistry.VersionedRegistryHandler;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Map;

/** 独立 JVM 测试只调用原有的包级扫描入口，不复制注册逻辑或扩大正式 API。 */
final class RegistryScan {
    private RegistryScan() {}

    static Map<String, VersionedRegistryHandler> rules() {
        return invoke("rules", MethodType.methodType(Map.class));
    }

    static Map<String, VersionedRegistryHandler> rules(Runnable register) {
        return invoke("rules", MethodType.methodType(Map.class, Runnable.class), register);
    }

    static void scan(ModFileScanData data, Dist dist, String mod, Map<String, ? extends VersionedRegistryHandler> rules) {
        invoke("scan", MethodType.methodType(void.class, ModFileScanData.class, Dist.class, String.class, Map.class),
                data, dist, mod, rules);
    }

    static void registerMembers(Map<String, VersionedRegistryHandler> rules, Dist dist) {
        invoke("registerMembers", MethodType.methodType(void.class, Map.class, Dist.class), rules, dist);
    }

    @SuppressWarnings("unchecked")
    private static <T> T invoke(String method, MethodType signature, Object... args) {
        try {
            var lookup = MethodHandles.privateLookupIn(AutoRegistry.class, MethodHandles.lookup())
                    .dropLookupMode(MethodHandles.Lookup.PRIVATE);
            return (T) lookup.findStatic(AutoRegistry.class, method, signature).invokeWithArguments(args);
        } catch (RuntimeException | Error error) {
            throw error;
        } catch (Throwable error) {
            throw new AssertionError("调用注册测试入口失败 " + method, error);
        }
    }
}
