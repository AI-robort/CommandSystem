package org.blackhuhu.commandsystem.register_list;

import net.neoforged.fml.ModContainer;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.ModConfigSpec;

/** 使用 NeoForge 的服务端配置，允许各世界在 serverconfig 中单独覆盖。 */
public final class ServerConfig {
    private static final ModConfigSpec SPEC;
    private static final ModConfigSpec.IntValue LIMIT;

    static {
        var builder = new ModConfigSpec.Builder();
        LIMIT = builder.comment("Maximum non-system accounts per world. Creating a new account at capacity",
                        "retires the longest uncontrolled account first. Offline bindings remain protected.")
                .defineInRange("worldAccountLimit", 128, 1, Integer.MAX_VALUE);
        SPEC = builder.build();
    }

    private ServerConfig() {}

    public static void register(ModContainer container) {
        container.registerConfig(ModConfig.Type.SERVER, SPEC);
    }

    public static int worldAccountLimit() {
        return SPEC.isLoaded() ? LIMIT.getAsInt() : LIMIT.getDefault();
    }
}
